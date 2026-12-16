/* SPDX-License-Identifier: GPL-3.0-or-later */
package qupath.ext.cispectralunmixing;

import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.regions.RegionRequest;

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.io.IOException;
import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/** Compute corrected tiles on demand in the original coordinate system. */
final class UnmixedImageServer extends AbstractTileableImageServer {
    private final String id = "ci-spectral-unmixing:" + UUID.randomUUID();
    private final ImageServer<BufferedImage> source;
    private final ImageServerMetadata metadata;
    private final ColorModel color;
    private final double[][] matrix;
    private final double[] bias;
    private final int[][] dependencies;
    private final boolean[] changed;
    private final boolean clip;
    private final BooleanSupplier cancelled;

    UnmixedImageServer(ImageServer<BufferedImage> source, String name, double[][] matrix, double[] bias, boolean clip,
                       BooleanSupplier cancelled) {
        this.source = source;
        this.matrix = matrix;
        this.bias = bias;
        this.clip = clip;
        this.cancelled = cancelled;
        metadata = new ImageServerMetadata.Builder(source.getMetadata())
                .name(name).rgb(false).pixelType(PixelType.FLOAT32)
                .levelsFromDownsamples(1).preferredTileSize(CISpectralUnmixing.TILE_SIZE, CISpectralUnmixing.TILE_SIZE)
                .build();
        color = ColorModelFactory.createColorModel(PixelType.FLOAT32, metadata.getChannels());
        dependencies = new int[matrix.length][];
        changed = new boolean[matrix.length];
        for (int c = 0; c < matrix.length; c++) {
            var row = matrix[c];
            dependencies[c] = IntStream.range(0, row.length).filter(input -> row[input] != 0).toArray();
            changed[c] = bias[c]!=0 || dependencies[c].length != 1 || row[c] != 1;
        }
    }

    @Override
    protected BufferedImage readTile(TileRequest tile) throws IOException {
        CISpectralUnmixing.checkCancelled(cancelled);
        var request = RegionRequest.createInstance(source.getPath(), tile.getRegionRequest());
        var raster = CISpectralUnmixing.requireRaster(source.readRegion(request), nChannels());
        int width = tile.getTileWidth();
        int height = tile.getTileHeight();
        if (raster.getWidth() != width || raster.getHeight() != height)
            throw new IOException("The image server returned an unexpected tile size.");
        int count = nChannels();
        var output = new float[count][width * height];
        var input = new double[count];
        var sourceType = source.getPixelType();
        for (int y = 0; y < height; y++) {
            CISpectralUnmixing.checkCancelled(cancelled);
            for (int x = 0; x < width; x++) {
                int offset = y * width + x;
                for (int c = 0; c < count; c++)
                    input[c] = CISpectralUnmixing.sample(raster, x + raster.getMinX(), y + raster.getMinY(),
                            c, sourceType);
                for (int c = 0; c < count; c++) {
                    double signal = input[c];
                    if (changed[c]) {
                        signal = bias[c];
                        for (int band : dependencies[c])
                            signal += matrix[c][band] * input[band];
                        if (clip)
                            signal = Math.max(0, signal);
                    }
                    if (Math.abs(signal) > Float.MAX_VALUE)
                        throw new IOException("An output intensity exceeds the float32 range.");
                    output[c][offset] = (float) signal;
                }
            }
        }
        var layout = new BandedSampleModel(DataBuffer.TYPE_FLOAT, width, height, count);
        var pixels = Raster.createWritableRaster(layout, new DataBufferFloat(output, width * height), null);
        return new BufferedImage(color, pixels, false, null);
    }

    @Override
    public ImageServerMetadata getOriginalMetadata() {
        return metadata;
    }

    @Override
    protected String createID() {
        return id;
    }

    @Override
    public Collection<URI> getURIs() {
        return List.of();
    }

    @Override
    protected ImageServerBuilder.ServerBuilder<BufferedImage> createServerBuilder() {
        return null;
    }

    @Override
    public String getServerType() {
        return "CI Spectral Unmixing";
    }
}
