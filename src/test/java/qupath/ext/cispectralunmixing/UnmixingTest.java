/* SPDX-License-Identifier: GPL-3.0-or-later */
package qupath.ext.cispectralunmixing;

import com.google.gson.JsonParser;
import org.apache.commons.math3.stat.correlation.PearsonsCorrelation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.servers.bioformats.BioFormatsServerBuilder;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class UnmixingTest {
    @TempDir Path folder;

    @Test
    void offsetInvarianceAcrossPlanesTilesAndModes() throws Exception {
        for (var method:CISpectralUnmixing.Method.values()) {
            var opt=new CISpectralUnmixing.Options(method,List.of(0,1),.25,0,1,3,false);
            var baseline=opt.withBackground(CISpectralUnmixing.Background.MANUAL,List.of(0.,10.),1,true);
            var known=opt.withBackground(CISpectralUnmixing.Background.MANUAL,List.of(100.,50.),1,true);
            var keep=known.withBackground(CISpectralUnmixing.Background.MANUAL,List.of(100.,50.),1,false);
            var auto=opt.withBackground(CISpectralUnmixing.Background.PERCENTILE,List.of(),0,true);
            var configs=List.of(baseline,known,keep,auto,opt);
            double reference=0;
            for (int i=0;i<configs.size();i++) {
                try (var source = new ExampleServer()) {
                    if(i!=0){source.xOffset=100;source.yOffset=40;}
                    var output=folder.resolve(method.name()+i+".ome.tif");
                    var result=CISpectralUnmixing.run(source,output,configs.get(i),null,0,0);
                    var report=JsonParser.parseString(Files.readString(result.report())).getAsJsonObject();
                    var pairs=report.getAsJsonArray("validation");
                    assertEquals(2,pairs.size());
                    var forward=pairs.get(1).getAsJsonObject();
                    assertTrue(forward.get("pixels").getAsInt()>0);
                    assertEquals(0.0,forward.get("clippedPercent").getAsDouble(),1e-8);
                    if(method==CISpectralUnmixing.Method.MANUAL)
                        assertEquals(.25,forward.get("slopeBefore").getAsDouble()-forward.get("slopeAfter").getAsDouble(),1e-6);
                    if(i==3) {
                        assertEquals(100,report.getAsJsonArray("backgroundByChannel").get(0).getAsDouble(),1e-5);
                        assertEquals(50,report.getAsJsonArray("backgroundByChannel").get(1).getAsDouble(),1e-5);
                    }
                    try(var reader=new BioFormatsServerBuilder().buildServer(output.toUri())) {
                        for(int t=0;t<2;t++)for(int z=0;z<2;z++){
                            var tile=reader.readRegion(1,510,10,6,1,z,t).getRaster();
                            for(int x=0;x<6;x++){
                                assertEquals(-2,tile.getSampleDouble(x,0,2),1e-5);
                                double actual=tile.getSampleDouble(x,0,1);
                                if(method!=CISpectralUnmixing.Method.PICASSO)
                                    assertEquals(10+5*z+3*t+(i==2?50:i==4?25:0),actual,1e-4);
                                if(t==0&&z==0&&x==0){
                                    if(i==0)reference=actual;
                                    else if(i!=4)assertEquals(reference+(i==2?50:0),actual,1e-4);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void twoWayOffsetAndLegacySettings() {
        var matrix=UnmixingMath.linear(3,2,0,.4,.2);
        var b=new double[]{45,0,122};
        var bias=UnmixingMath.intercept(matrix,b,false);
        assertEquals(85,matrix[0][0]*(45+72)+matrix[0][2]*(122+88)+bias[0],1e-6);
        assertEquals(202,matrix[2][0]*(45+72)+matrix[2][2]*(122+88)+bias[2],1e-6);
        assertEquals(0,bias[1]);
        var old=new com.google.gson.Gson().fromJson("{\"method\":\"MANUAL\",\"channels\":[0,1]}",CISpectralUnmixing.Options.class);
        assertEquals(CISpectralUnmixing.Background.NONE,old.background());
        assertEquals(15,UnmixingMath.percentile(new double[]{30,10,20},25));
        assertThrows(IllegalArgumentException.class,()->old.withBackground(CISpectralUnmixing.Background.MANUAL,List.of(2.),1,false));
        assertThrows(IllegalArgumentException.class,()->old.withBackground(CISpectralUnmixing.Background.PERCENTILE,List.of(),65,false));
    }

    @Test
    void invertsBidirectionalMixingInRawIntensityUnits() {
        var matrix = UnmixingMath.linear(4, 2, 0, 0.4, 0.2);
        double measuredSource = 80 + 0.2 * 40;
        double measuredTarget = 40 + 0.4 * 80;
        assertEquals(40, matrix[0][0] * measuredTarget + matrix[0][2] * measuredSource, 1e-10);
        assertEquals(80, matrix[2][0] * measuredTarget + matrix[2][2] * measuredSource, 1e-10);
        assertArrayEquals(new double[]{0, 1, 0, 0}, matrix[1]);
        assertThrows(IllegalArgumentException.class, () -> UnmixingMath.linear(2, 0, 1, 2, 0.5));
    }

    @Test
    void fitsSyntheticOneWayMixingByCorrelationAndMutualInformation() {
        int levels = 128;
        var source = new double[levels * levels];
        var target = new double[source.length];
        for (int i = 0; i < source.length; i++) {
            source[i] = i % levels;
            target[i] = 25 + i / levels + 0.4 * source[i];
        }
        assertEquals(0.4, UnmixingMath.correlationAlpha(source, target, 1), 1e-10);
        assertEquals(0.25, UnmixingMath.correlationAlpha(source, target, 0.25), 1e-10);
        var fit = UnmixingMath.picasso(new double[][]{source, target}, new int[]{0, 2}, 3, 1, 3,
                () -> false, n -> {});
        assertEquals(-0.4, fit.matrix()[2][0], 0.04);
        assertEquals(1, fit.matrix()[2][2], 0.02);
        assertArrayEquals(new double[]{0, 1, 0}, fit.matrix()[1]);
    }

    @Test
    void exportsPyramidWithAllPlanesAndChannelMetadata() throws Exception {
        try (var source = new ExampleServer()) {
            var output = folder.resolve("corrected.ome.tif");
            var roi = ROIs.createRectangleROI(20, 2, 80, 42, ImagePlane.getPlane(1, 1));
            var options = CISpectralUnmixing.Options.correlation(0, 1, 1, true);
            var result = CISpectralUnmixing.run(source, output, options, roi, 1, 1);
            assertEquals(output, result.image());
            assertTrue(Files.size(result.report()) > 0);
            try (var reader = Files.newBufferedReader(result.report())) {
                var report = JsonParser.parseReader(reader).getAsJsonObject();
                assertEquals(0.25, report.get("estimatedForwardAlpha").getAsDouble(), 1e-8);
                assertEquals(1, report.getAsJsonObject("fitRegion").get("z").getAsInt());
                assertEquals(1, report.getAsJsonObject("fitRegion").get("t").getAsInt());
                assertEquals(80 * 42, report.get("fitPixels").getAsInt());
            }
            try (var corrected = new BioFormatsServerBuilder().buildServer(output.toUri())) {
                assertNotNull(corrected);
                assertEquals(source.getWidth(), corrected.getWidth());
                assertEquals(source.getHeight(), corrected.getHeight());
                assertEquals(source.nChannels(), corrected.nChannels());
                assertEquals(2, corrected.nZSlices());
                assertEquals(2, corrected.nTimepoints());
                assertEquals(2, corrected.nResolutions());
                assertEquals(PixelType.FLOAT32, corrected.getPixelType());
                assertEquals("Source fluorophore", corrected.getChannel(0).getName());
                assertEquals(source.getChannel(0).getColor(), corrected.getChannel(0).getColor());
                var calibration = corrected.getPixelCalibration();
                assertEquals(0.3, calibration.getPixelWidthMicrons(), 1e-8);
                assertEquals(0.4, calibration.getPixelHeightMicrons(), 1e-8);
                assertEquals(1.7, calibration.getZSpacingMicrons(), 1e-8);
                for (int t = 0; t < 2; t++) {
                    for (int z = 0; z < 2; z++) {
                        var raster = corrected.readRegion(1, 1001, 23, 1, 1, z, t).getRaster();
                        assertEquals(ExampleServer.signal(1001, z, t), raster.getSampleFloat(0, 0, 0), 1e-5);
                        assertEquals(23 + 10 + 5 * z + 3 * t, raster.getSampleFloat(0, 0, 1), 1e-5);
                        assertEquals(-2.0, raster.getSampleFloat(0, 0, 2), 1e-5);
                    }
                }
            }
            assertFalse(source.closed, "The source is owned by QuPath.");
            assertThrows(java.io.IOException.class,
                    () -> CISpectralUnmixing.run(source, output, options, roi, 1, 1));
        }
    }

    @Test
    void cancellationDoesNotPublishEitherOutput() throws Exception {
        try (var source = new ExampleServer()) {
            var output = folder.resolve("cancelled.ome.tif");
            var options = CISpectralUnmixing.Options.manual(0, 1, 0.25, 0, true);
            var cancelled = new AtomicBoolean();
            assertThrows(CancellationException.class, () ->
                    CISpectralUnmixing.run(source, output, options, null, 0, 0, cancelled::get,
                            status -> cancelled.set(true)));
            try (var paths = Files.list(folder)) {
                assertEquals(0, paths.count());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void exportsAndReopensFigshareValidationImages(int channels) throws Exception {
        var data = System.getProperty("picassoDataDir");
        assumeTrue(data != null, "Set -PpicassoDataDir to the extracted PICASSO directory.");
        var input = Path.of(data, channels + "-color unmixing validation", "Before unmixing.tif");
        assertTrue(Files.isRegularFile(input), input.toString());
        var output = folder.resolve(channels + "-color.ome.tif");
        try (var source = new BioFormatsServerBuilder().buildServer(input.toUri())) {
            assertNotNull(source);
            assertEquals(channels, source.nChannels());
            var options = channels == 2
                    ? CISpectralUnmixing.Options.correlation(0, 1, 1.25, true)
                    : CISpectralUnmixing.Options.picasso(List.of(0, 1, 2), 1, 5, true);
            var result = CISpectralUnmixing.run(source, output, options, null, 0, 0);
            try (var corrected = new BioFormatsServerBuilder().buildServer(result.image().toUri())) {
                assertNotNull(corrected);
                assertEquals(channels, corrected.nChannels());
                assertEquals(source.getWidth(), corrected.getWidth());
                assertEquals(source.getHeight(), corrected.getHeight());
                var before = source.readRegion(1, 0, 0, source.getWidth(), source.getHeight()).getRaster();
                var after = corrected.readRegion(1, 0, 0, source.getWidth(), source.getHeight()).getRaster();
                var originalDependence = absoluteCorrelations(before);
                var correctedDependence = absoluteCorrelations(after);
                System.out.printf("%d-color Figshare fixture, mean absolute channel correlation %.4f → %.4f%n",
                        channels, originalDependence, correctedDependence);
                assertTrue(correctedDependence < originalDependence,
                        () -> "Expected reduced pairwise dependence but got " + originalDependence + " → "
                                + correctedDependence);
            }
        }
    }

    private static double absoluteCorrelations(Raster raster) {
        var bands = new double[raster.getNumBands()][];
        for (int c = 0; c < bands.length; c++)
            bands[c] = raster.getSamples(0, 0, raster.getWidth(), raster.getHeight(), c, (double[]) null);
        var pearson = new PearsonsCorrelation();
        double sum = 0;
        int pairs = 0;
        for (int c = 0; c < bands.length; c++) {
            for (int other = c + 1; other < bands.length; other++) {
                sum += Math.abs(pearson.correlation(bands[c], bands[other]));
                pairs++;
            }
        }
        return sum / pairs;
    }

    private static final class ExampleServer extends AbstractTileableImageServer {
        private final ImageServerMetadata metadata = new ImageServerMetadata.Builder(getClass(), "example", 1080, 48)
                .name("Synthetic fluorescence").sizeZ(2).sizeT(2).pixelType(PixelType.FLOAT32)
                .channels(List.of(ImageChannel.getInstance("Source fluorophore", 0xff00ff),
                        ImageChannel.getInstance("Target fluorophore", 0x55ff00),
                        ImageChannel.getInstance("Other", 0xff8800)))
                .pixelSizeMicrons(0.3, 0.4).zSpacingMicrons(1.7).timepoints(TimeUnit.SECONDS, 0, 2.5)
                .levelsFromDownsamples(1).preferredTileSize(512, 48).build();
        private boolean closed;
        private float xOffset,yOffset;

        private static int signal(int x, int z, int t) {
            return (x % 137) * 4 + z * 5 + t * 3;
        }

        @Override
        protected BufferedImage readTile(TileRequest tile) {
            int width = tile.getTileWidth();
            int height = tile.getTileHeight();
            var samples = new float[3][width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int index = y * width + x;
                    int signal = signal(tile.getTileX() + x, tile.getZ(), tile.getT());
                    samples[0][index] = signal+xOffset;
                    samples[1][index] = yOffset+0.25f * signal + tile.getTileY() + y + 10 + 5 * tile.getZ() + 3 * tile.getT();
                    samples[2][index] = -2;
                }
            }
            var model = new BandedSampleModel(DataBuffer.TYPE_FLOAT, width, height, samples.length);
            var raster = Raster.createWritableRaster(model, new DataBufferFloat(samples, width * height), null);
            return new BufferedImage(ColorModelFactory.createColorModel(PixelType.FLOAT32, metadata.getChannels()),
                    raster, false, null);
        }

        @Override
        protected String createID() {
            return "example";
        }

        @Override
        public ImageServerMetadata getOriginalMetadata() {
            return metadata;
        }

        @Override
        protected ImageServerBuilder.ServerBuilder<BufferedImage> createServerBuilder() {
            return null;
        }

        @Override
        public java.util.Collection<java.net.URI> getURIs() {
            return List.of();
        }

        @Override
        public String getServerType() {
            return "synthetic";
        }

        @Override
        public void close() throws Exception {
            closed = true;
            super.close();
        }
    }
}
