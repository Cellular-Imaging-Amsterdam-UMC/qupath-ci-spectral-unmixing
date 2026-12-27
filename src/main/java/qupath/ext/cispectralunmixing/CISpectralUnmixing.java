/* SPDX-License-Identifier: GPL-3.0-or-later */
package qupath.ext.cispectralunmixing;

import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.images.writers.ome.zarr.PyramidalOMEZarrWriter;
import qupath.lib.io.GsonTools;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Run spectral bleed-through correction on a QuPath image server. */
public final class CISpectralUnmixing {
    static final int TILE_SIZE = 512;
    private static final int FIT_PIXELS = 65_536;
    private static final int MIN_FIT_PIXELS = 128;

    private CISpectralUnmixing() {}

    public enum Method {
        MANUAL("Linear · manual coefficients"),
        CORRELATION("Linear · estimate by correlation"),
        PICASSO("PICASSO-style · mutual information");

        private final String label;

        Method(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * Channels, Z and T are zero-based. For linear methods the first channel is the source
     * and the second is the target. The alpha limit applies to each fitted subtraction.
     */
    public enum Background {
        NONE("None · original intensities"), PERCENTILE("Estimate · low percentile"), MANUAL("Known offset per channel");
        private final String label;
        Background(String label){this.label=label;}
        @Override public String toString(){return label;}
    }

    /** Offsets are measured detector baselines, in the same order as channels. */
    public record Options(Method method, List<Integer> channels, double forwardAlpha, double reverseAlpha,
                          double alphaLimit, int iterations, boolean clipNegative,
                          Background background, List<Double> offsets, double percentile, boolean removeBackground) {
        public Options(Method method, List<Integer> channels, double forwardAlpha, double reverseAlpha,
                       double alphaLimit, int iterations, boolean clipNegative) {
            this(method, channels, forwardAlpha, reverseAlpha, alphaLimit, iterations, clipNegative,
                    Background.NONE, List.of(), 1, false);
        }
        public Options withBackground(Background mode, List<Double> values, double percent, boolean remove) {
            return new Options(method,channels,forwardAlpha,reverseAlpha,alphaLimit,iterations,clipNegative,
                    mode,values,percent,remove);
        }
        public Options {
            if (background == null) background=Background.NONE;
            if (channels == null) throw new IllegalArgumentException("Select the channels to unmix.");
            offsets = offsets == null ? List.of() : List.copyOf(offsets);
            if (background == Background.MANUAL && (offsets.size()!=channels.size()
                    || offsets.stream().anyMatch(x -> !Double.isFinite(x) || Math.abs(x)>Float.MAX_VALUE)))
                throw new IllegalArgumentException("Enter one finite offset per selected channel.");
            if (background == Background.PERCENTILE && !(percentile>=0 && percentile<=50))
                throw new IllegalArgumentException("Enter a background percentile between 0 and 50.");
            if (background != Background.MANUAL) offsets=List.of();
            if (background != Background.PERCENTILE) percentile=1;
            if (background == Background.NONE) removeBackground=false;
            channels = List.copyOf(channels);
            if (method == null || channels.size() < 2 || channels.stream().distinct().count() != channels.size())
                throw new IllegalArgumentException("Select at least two distinct channels.");
            if (method != Method.PICASSO && channels.size() != 2)
                throw new IllegalArgumentException("Select exactly two channels for linear correction.");
            if (!Double.isFinite(forwardAlpha) || !Double.isFinite(reverseAlpha) || forwardAlpha < 0 || reverseAlpha < 0)
                throw new IllegalArgumentException("Enter non-negative, finite coefficients.");
            if (method != Method.MANUAL && (!Double.isFinite(alphaLimit) || alphaLimit <= 0 || alphaLimit > 10))
                throw new IllegalArgumentException("Enter a maximum coefficient greater than 0 and at most 10.");
            if (method == Method.PICASSO && (iterations < 1 || iterations > 20))
                throw new IllegalArgumentException("Enter between 1 and 20 PICASSO sweeps.");
        }

        public static Options manual(int source, int target, double forward, double reverse, boolean clip) {
            return new Options(Method.MANUAL, List.of(source, target), forward, reverse, 0, 0, clip);
        }

        public static Options correlation(int source, int target, double limit, boolean clip) {
            return new Options(Method.CORRELATION, List.of(source, target), 0, 0, limit, 0, clip);
        }

        public static Options picasso(List<Integer> channels, double limit, int iterations, boolean clip) {
            return new Options(Method.PICASSO, channels, 0, 0, limit, iterations, clip);
        }
    }

    public record Result(Path image, Path report) {}

    private record FitRegion(int x, int y, int width, int height, int z, int t, double downsample, String roiWkt) {}
    private record Samples(double[][] values, FitRegion region) {}
    private record Report(String extensionVersion, String input, List<String> channelNames, Options options,
                          FitRegion fitRegion, int fitPixels, int sweeps, Double estimatedForwardAlpha,
                          double[][] unmixingMatrix, double[] backgroundByChannel, double[] outputIntercept, java.util.List<PairCheck> validation) {}

    private record PairCheck(String source,String target,int pixels,double backgroundSource,double backgroundTarget,
                             Double slopeBefore,Double slopeAfter,double clippedPercent,String note) {}

    // Regression against the same source channel before and after the affine correction.
    // Association can reflect real co-localization as well as optical bleed-through.
    private static java.util.List<PairCheck> validatePairs(Samples samples,int[] channels,double[][] matrix,
            double[] background,Options options,java.util.List<String> names,BooleanSupplier cancelled){
        var checks=new java.util.ArrayList<PairCheck>();
        if(samples==null)return checks;
        var values=samples.values();
        int n=values[0].length;
        for(int j=0;j<channels.length;j++){
            int b=channels[j],clipped=0;
            var corrected=new double[n];
            for(int k=0;k<n;k++){
                if((k&4095)==0)checkCancelled(cancelled);
                double y=options.removeBackground()?0:background[b];
                for(int c=0;c<channels.length;c++)y+=matrix[b][channels[c]]*values[c][k];
                if(options.clipNegative()&&y<0){clipped++;y=0;}
                corrected[k]=y;
            }
            for(int i=0;i<channels.length;i++){
                if(i==j)continue;
                int a=channels[i];
                double mx=0,my=0,mc=0,xx=0,xy=0,xc=0;
                for(int k=0;k<n;k++){
                    double dx=values[i][k]-mx;
                    mx+=dx/(k+1);my+=(values[j][k]-my)/(k+1);mc+=(corrected[k]-mc)/(k+1);
                    xx+=dx*(values[i][k]-mx);
                    xy+=dx*(values[j][k]-my);
                    xc+=dx*(corrected[k]-mc);
                }
                checks.add(new PairCheck(names.get(a),names.get(b),n,background[a],background[b],
                        xx>0?xy/xx:null,xx>0?xc/xx:null,100.0*clipped/n,
                        xx<=0?"Constant source, slope undefined":"Association on fit plane, not a pure bleed-through estimate"));
            }
        }
        return checks;
    }

    /** Apply one affine transform across all Z slices and timepoints in a float32 OME-TIFF or OME-Zarr. */
    public static Result run(ImageServer<BufferedImage> source, Path output, Options options, ROI fitRoi, int z, int t)
            throws IOException {
        return run(source, output, options, fitRoi, z, t, () -> false, message -> {});
    }

    static Result run(ImageServer<BufferedImage> source, Path output, Options options, ROI fitRoi, int z, int t,
                      BooleanSupplier cancelled, Consumer<String> status) throws IOException {
        validateSource(source);
        validateChannels(source, options);
        var destination = output.toAbsolutePath().normalize();
        var reportPath = reportPath(destination);
        if (Files.exists(destination) || Files.exists(reportPath))
            throw new IOException("The output image or its JSON report already exists. Choose a new file name.");

        checkCancelled(cancelled);
        double[][] matrix;
        Samples samples = null;
        Double estimatedAlpha = null;
        int sweeps = 0;
        var channels = options.channels().stream().mapToInt(Integer::intValue).toArray();
        if (options.method()!=Method.MANUAL || options.background()==Background.PERCENTILE) {
            status.accept("Sampling the fitting plane…");
            samples=readSamples(source, channels, fitRoi, z, t, cancelled);
        }
        double[] background=new double[source.nChannels()];
        for (int i=0; i<channels.length; i++) {
            double offset=switch(options.background()) {
                case NONE -> 0;
                case MANUAL -> options.offsets().get(i);
                case PERCENTILE -> UnmixingMath.percentile(samples.values()[i],options.percentile());
            };
            background[channels[i]]=offset;
            if (samples!=null && offset!=0) {
                var band=samples.values()[i];
                for(int k=0;k<band.length;k++)band[k]-=offset;
            }
        }
        if (options.method() == Method.MANUAL) {
            matrix = UnmixingMath.linear(source.nChannels(), channels[0], channels[1],
                    options.forwardAlpha(), options.reverseAlpha());
        } else {
            switch (options.method()) {
                case CORRELATION -> {
                    estimatedAlpha = UnmixingMath.correlationAlpha(samples.values()[0], samples.values()[1],
                            options.alphaLimit());
                    matrix = UnmixingMath.linear(source.nChannels(), channels[0], channels[1], estimatedAlpha, 0);
                }
                case PICASSO -> {
                    status.accept("Fitting mutual-information corrections…");
                    var fit = UnmixingMath.picasso(samples.values(), channels, source.nChannels(),
                            options.alphaLimit(), options.iterations(), cancelled,
                            completed -> status.accept("Completed fitting sweep " + completed + " of "
                                    + options.iterations() + "…"));
                    matrix = fit.matrix();
                    sweeps = fit.sweeps();
                }
                default -> throw new IllegalStateException("Unknown fitting method.");
            }
        }
        validateMatrix(matrix);
        checkCancelled(cancelled);
        var names = source.getMetadata().getChannels().stream().map(channel -> channel.getName()).toList();
        // Manual correction also gets a diagnostic sample where one is available.
        if(samples==null){
            try{
                samples=readSamples(source,channels,fitRoi,z,t,cancelled);
                for(int c=0;c<channels.length;c++)
                    for(int i=0;i<samples.values()[c].length;i++)samples.values()[c][i]-=background[channels[c]];
            }catch(IllegalArgumentException|IOException e){
                status.accept("No suitable sample for spectral validation.");
            }
        }
        var report = new Report(CISpectralUnmixing.class.getPackage().getImplementationVersion(), source.getPath(),
                names, options, samples == null ? null : samples.region(),
                samples == null ? 0 : samples.values()[0].length, sweeps, estimatedAlpha, matrix, background,
                UnmixingMath.intercept(matrix,background,options.removeBackground()),
                validatePairs(samples,channels,matrix,background,options,names,cancelled));
        status.accept("Writing the corrected image and report…");
        return export(source, destination, reportPath, report, cancelled);
    }

    static void validateSource(ImageServer<BufferedImage> source) {
        if (source.isRGB() || source.nChannels() < 2)
            throw new IllegalArgumentException("Open a non-RGB fluorescence image with at least two channels.");
    }

    private static void validateChannels(ImageServer<BufferedImage> source, Options options) {
        for (int channel : options.channels()) {
            if (channel < 0 || channel >= source.nChannels())
                throw new IllegalArgumentException("Channel index is outside the image: " + channel);
        }
    }

    static Path reportPath(Path output) {
        var name = output.getFileName();
        if (name == null || !name.toString().toLowerCase(Locale.ROOT).matches(".+\\.ome\\.(tiff?|zarr)"))
            throw new IllegalArgumentException("Use an output name ending in .ome.tif, .ome.tiff or .ome.zarr.");
        return output.resolveSibling(name + ".json");
    }

    private static Samples readSamples(ImageServer<BufferedImage> source, int[] channels, ROI roi, int z, int t,
                                       BooleanSupplier cancelled) throws IOException {
        if (roi != null && !roi.isArea())
            throw new IllegalArgumentException("Select an area annotation for fitting.");
        int x = roi == null ? 0 : (int) Math.max(0, Math.floor(roi.getBoundsX()));
        int y = roi == null ? 0 : (int) Math.max(0, Math.floor(roi.getBoundsY()));
        int maxX = roi == null ? source.getWidth()
                : (int) Math.min(source.getWidth(), Math.ceil(roi.getBoundsX() + roi.getBoundsWidth()));
        int maxY = roi == null ? source.getHeight()
                : (int) Math.min(source.getHeight(), Math.ceil(roi.getBoundsY() + roi.getBoundsHeight()));
        int width = maxX - x;
        int height = maxY - y;
        if (width <= 0 || height <= 0 || z < 0 || z >= source.nZSlices() || t < 0 || t >= source.nTimepoints())
            throw new IllegalArgumentException("The selected fitting area or plane is outside the image.");

        double downsample = Math.max(1, Math.sqrt((double) width * height / FIT_PIXELS));
        // Keep both axes represented even in a narrow fitting area.
        downsample = Math.min(downsample, Math.min(width, height));
        var request = RegionRequest.createInstance(source.getPath(), downsample, x, y, width, height, z, t);
        var raster = requireRaster(source.readRegion(request), source.nChannels());
        var values = new double[channels.length][Math.multiplyExact(raster.getWidth(), raster.getHeight())];
        var pixel = new double[channels.length];
        double stepX = (double) width / raster.getWidth();
        double stepY = (double) height / raster.getHeight();
        int count = 0;
        for (int row = 0; row < raster.getHeight(); row++) {
            checkCancelled(cancelled);
            for (int col = 0; col < raster.getWidth(); col++) {
                if (roi != null && !roi.contains(x + (col + 0.5) * stepX, y + (row + 0.5) * stepY))
                    continue;
                boolean finite = true;
                for (int i = 0; i < channels.length; i++) {
                    pixel[i] = sample(raster, col + raster.getMinX(), row + raster.getMinY(), channels[i],
                            source.getPixelType());
                    finite &= Double.isFinite(pixel[i]);
                }
                if (finite) {
                    for (int i = 0; i < channels.length; i++)
                        values[i][count] = pixel[i];
                    count++;
                }
            }
        }
        if (count < MIN_FIT_PIXELS)
            throw new IllegalArgumentException("Fitting needs at least " + MIN_FIT_PIXELS
                    + " finite sample pixels. Select a larger area with usable signal.");
        for (int i = 0; i < channels.length; i++)
            values[i] = Arrays.copyOf(values[i], count);
        var region = new FitRegion(x, y, width, height, z, t, downsample,
                roi == null ? null : roi.getGeometry().toText());
        return new Samples(values, region);
    }

    static Raster requireRaster(BufferedImage image, int channels) throws IOException {
        if (image == null || image.getRaster().getNumBands() != channels)
            throw new IOException("The image server did not return the expected raw channel bands.");
        return image.getRaster();
    }

    static double sample(Raster raster, int x, int y, int channel, PixelType pixelType) {
        double value = raster.getSampleDouble(x, y, channel);
        if (pixelType == PixelType.UINT32 && value < 0)
            return value + 0x1_0000_0000L;
        return value;
    }

    private static void validateMatrix(double[][] matrix) {
        for (var row : matrix) {
            for (double weight : row) {
                if (!Double.isFinite(weight))
                    throw new IllegalArgumentException("The fitted transform is unstable. Lower the maximum coefficient.");
            }
        }
    }

    private static Result export(ImageServer<BufferedImage> source, Path output, Path reportPath, Report report,
                                 BooleanSupplier cancelled) throws IOException {
        Files.createDirectories(output.getParent());
        var staging = Files.createTempDirectory(output.getParent(), ".ci-unmixing-");
        var stagedImage = staging.resolve(output.getFileName());
        var stagedReport = staging.resolve(reportPath.getFileName());
        try {
            writeImage(source, stagedImage, report, cancelled);
            checkCancelled(cancelled);
            try (var writer = Files.newBufferedWriter(stagedReport)) {
                GsonTools.getPrettyPrintInstance().toJson(report, writer);
                writer.newLine();
            }
            checkCancelled(cancelled);
            Files.move(stagedReport, reportPath);
            try {
                Files.move(stagedImage, output);
            } catch (IOException failure) {
                try {
                    Files.deleteIfExists(reportPath);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            return new Result(output, reportPath);
        } finally {
            try (var files = Files.walk(staging)) {
                for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(file);
            }
        }
    }

    private static void writeImage(ImageServer<BufferedImage> source, Path output, Report report,
                                   BooleanSupplier cancelled) throws IOException {
        var scales = new ArrayList<Double>();
        scales.add(1.0);
        var shortAxis = Math.min(source.getWidth(), source.getHeight());
        var longAxis = Math.max(source.getWidth(), source.getHeight());
        boolean zarr = output.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".ome.zarr");
        for (double scale = 2; (!zarr || longAxis > 2048) && longAxis / (scale / 2) > 1024 && shortAxis / scale >= 1; scale *= 2)
            scales.add(scale);
        double[] downsamples = scales.stream().mapToDouble(Double::doubleValue).toArray();
        try (var corrected = new UnmixedImageServer(source, output.getFileName().toString(),
                report.unmixingMatrix(), report.outputIntercept(), report.options().clipNegative(), cancelled)) {
            if (zarr) {
                new PyramidalOMEZarrWriter.Builder(corrected).tileSize(longAxis <= 2048 ? longAxis : 1024).downsamples(downsamples)
                        // Writer workers are interrupted during normal pool shutdown.
                        .onProgress(fraction -> { if(cancelled.getAsBoolean())throw new CancellationException("Spectral unmixing cancelled."); })
                        .build(output.toString()).writeImage();
                checkCancelled(cancelled);
            } else if (downsamples.length == 1) {
                writeSeries(corrected, output, downsamples);
            } else {
                try (var pyramid = ImageServers.pyramidalizeTiled(corrected, TILE_SIZE, TILE_SIZE, downsamples)) {
                    writeSeries(pyramid, output, downsamples);
                }
            }
        } catch (CancellationException error) {
            throw error;
        } catch (Exception error) {
            // The OME writer can wrap exceptions raised by a cancelled tile read.
            checkCancelled(cancelled);
            if (error instanceof IOException ioError)
                throw ioError;
            throw new IOException("Could not write the unmixed image.", error);
        }
    }

    private static void writeSeries(ImageServer<BufferedImage> server, Path output, double[] downsamples)
            throws Exception {
        new OMEPyramidWriter.Builder(server)
                .channelsPlanar().allZSlices().allTimePoints()
                .losslessCompression().tileSize(TILE_SIZE).downsamples(downsamples)
                .build().writeSeries(output.toString());
    }

    static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Spectral unmixing was cancelled.");
    }
}
