package qupath.ext.cispectralunmixing;

import com.google.gson.*;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.function.*;

public final class WorkflowUnmixing {
    public static JsonObject configure(QuPathGUI gui, ImageData<BufferedImage> image, JsonObject old) {
        return configure(gui, gui.getStage(), image, old);
    }

    public static JsonObject configure(QuPathGUI gui, javafx.stage.Window owner,
                                       ImageData<BufferedImage> image, JsonObject old) {
        if (image.getServer().nChannels() < 2)
            throw new IllegalArgumentException("Choose an image with at least two fluorescence channels.");
        var gson = new Gson();
        var dialog = new UnmixingDialog(gui, image, gui.getProject().getPath().getParent().resolve("unmixed.ome.zarr"));
        dialog.forWorkflow(old.isEmpty() ? null : gson.fromJson(old, CISpectralUnmixing.Options.class));
        return dialog.show(owner).map(request -> gson.toJsonTree(request.options()).getAsJsonObject()).orElse(null);
    }

    public static void validateRunSettings(JsonObject config) {
        var o=new Gson().fromJson(config,CISpectralUnmixing.Options.class);
        if(o.method()==CISpectralUnmixing.Method.MANUAL)
            UnmixingMath.linear(2,0,1,o.forwardAlpha(),o.reverseAlpha());
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
              List<ProjectImageEntry<BufferedImage>> images, JsonObject config, Path folder,
              BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        if (config.isEmpty()) throw new IllegalArgumentException("Configure spectral unmixing before running.");
        var options = new Gson().fromJson(config, CISpectralUnmixing.Options.class);
        var results = new ArrayList<ProjectImageEntry<BufferedImage>>();
        for (int i = 0; i < images.size(); i++) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            var entry = images.get(i);
            var data = entry.readImageData();
            final int index = i;
            try (var image = data.getServer()) {
                var filename = entry.getImageName().replaceFirst("(?i)(?:\\.ome)?\\.(?:zarr|tiff?)$", "")
                        .replaceAll("[^A-Za-z0-9 _.-]", "_");
                var output = folder.resolve(String.format("%03d-%s-unmixed.ome.zarr", i + 1, filename));
                var result = CISpectralUnmixing.run(image, output, options, null, 0, 0, cancelled,
                        message -> progress.accept((double)index/images.size(), entry.getImageName() + " · " + message));
                var task = new FutureTask<>(() -> {
                    if (cancelled.getAsBoolean() || gui != null && gui.getProject() != project) throw new CancellationException();
                    var added = CISpectralUnmixingExtension.addToProject(project, result.image());
                    if (gui != null) gui.refreshProject();
                    return added;
                });
                if (gui == null) task.run(); else javafx.application.Platform.runLater(task);
                results.add(task.get());
            }
            progress.accept((double)(i+1)/images.size(), entry.getImageName() + " · Saved");
        }
        return List.copyOf(results);
    }

    private WorkflowUnmixing() {}
}
