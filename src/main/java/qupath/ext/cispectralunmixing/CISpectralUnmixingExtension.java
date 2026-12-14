/* SPDX-License-Identifier: GPL-3.0-or-later */
package qupath.ext.cispectralunmixing;

import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import org.slf4j.LoggerFactory;
import qupath.lib.common.Version;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.commands.Commands;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.extensions.QuPathExtension;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.ServerTools;
import qupath.lib.projects.Project;
import qupath.lib.projects.Projects;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CISpectralUnmixingExtension implements QuPathExtension {
    static final String NAME = "CI Spectral Unmixing";
    private static final String DOCS =
            "https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-spectral-unmixing#readme";
    private static final org.slf4j.Logger logger = LoggerFactory.getLogger(CISpectralUnmixingExtension.class);
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    private boolean installed;

    @Override
    public void installExtension(QuPathGUI qupath) {
        if (installed)
            return;
        installed = true;
        var run = CiUi.item("Run Unmixing");
        run.disableProperty().bind(busy.or(qupath.imageDataProperty().isNull()));
        run.setOnAction(event -> {
            var data = qupath.getImageData();
            if (data == null)
                return;
            try {
                CISpectralUnmixing.validateSource(data.getServer());
            } catch (IllegalArgumentException error) {
                Dialogs.showErrorMessage(NAME, error.getMessage());
                return;
            }
            var project = qupath.getProject();
            new UnmixingDialog(qupath, data, defaultOutput(data.getServer(), project))
                    .show().ifPresent(request -> run(qupath, project, data, request));
        });
        var script = CiUi.item("Open example Groovy script");
        script.setOnAction(event -> showScript(qupath));
        var docs = CiUi.item("Open documentation");
        docs.setOnAction(event -> QuPathGUI.openInBrowser(DOCS));
        var menu = qupath.getMenu("Extensions>" + NAME, true);
        var menuIcon = new javafx.scene.image.ImageView(new javafx.scene.image.Image(
                CISpectralUnmixingExtension.class.getResourceAsStream("workflow-step.png")));
        menuIcon.setFitWidth(16);
        menuIcon.setFitHeight(16);
        menuIcon.setPreserveRatio(true);
        menu.setGraphic(menuIcon);
        var batch = CiBatch.action(qupath, "CI Spectral Unmixing", WorkflowUnmixing::configure, WorkflowUnmixing::run);
        menu.getItems().addAll(run, batch, new SeparatorMenuItem(), script, docs);
        CiGuide.install(qupath, menu);
    }

    private void run(QuPathGUI qupath, Project<BufferedImage> project, ImageData<BufferedImage> original,
                     UnmixingDialog.Request request) {
        var cancelled = new AtomicBoolean();
        var task = new Task<CISpectralUnmixing.Result>() {
            @Override
            protected CISpectralUnmixing.Result call() throws Exception {
                return CISpectralUnmixing.run(original.getServer(), request.output(), request.options(),
                        request.fitRoi(), request.z(), request.t(), cancelled::get, this::updateMessage);
            }
        };
        var progress = CiUi.<Void>dialog();
        progress.setTitle(NAME + " — Running");
        progress.initOwner(qupath.getStage());
        progress.initModality(Modality.NONE);
        var pane = progress.getDialogPane();
        UnmixingDialog.style(pane);
        pane.setHeader(UnmixingDialog.header(ServerTools.getDisplayableImageName(original.getServer())));
        pane.getButtonTypes().add(ButtonType.CANCEL);
        var status = new Label();
        status.setWrapText(true);
        status.textProperty().bind(task.messageProperty().map(message -> message.isEmpty() ? "Preparing…" : message));
        var bar = new ProgressBar();
        bar.setMaxWidth(Double.MAX_VALUE);
        var body = new VBox(8, status, bar);
        body.getStyleClass().add("unmixing-progress");
        body.setPrefWidth(500);
        pane.setContent(body);
        progress.setOnShown(event -> UnmixingDialog.applyIcon(pane));
        var cancelButton = pane.lookupButton(ButtonType.CANCEL);
        Runnable cancel = () -> {
            cancelled.set(true);
            cancelButton.setDisable(true);
            status.textProperty().unbind();
            status.setText("Cancelling…");
        };
        cancelButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            cancel.run();
        });
        progress.setOnCloseRequest(event -> {
            event.consume();
            cancel.run();
        });
        Runnable finish = () -> {
            progress.setOnCloseRequest(null);
            progress.close();
            busy.set(false);
        };
        task.setOnSucceeded(event -> {
            finish.run();
            presentResult(qupath, project, original, request.openResult(), task.getValue());
        });
        task.setOnFailed(event -> {
            finish.run();
            var error = task.getException();
            if (cancelled.get() || error instanceof CancellationException) {
                Dialogs.showInfoNotification(NAME, "Spectral unmixing cancelled.");
            } else {
                logger.error("Spectral unmixing failed", error);
                Dialogs.showErrorMessage(NAME, error);
            }
        });
        task.setOnCancelled(event -> finish.run());
        busy.set(true);
        progress.show();
        try {
            qupath.getThreadPoolManager().getSingleThreadExecutor(this).submit(task);
        } catch (RuntimeException error) {
            finish.run();
            Dialogs.showErrorMessage(NAME, error);
        }
    }

    private static void presentResult(QuPathGUI qupath, Project<BufferedImage> project, ImageData<BufferedImage> original,
                                      boolean openResult, CISpectralUnmixing.Result result) {
        var saved = "Saved " + result.image();
        if (qupath.getProject() != project) {
            Dialogs.showWarningNotification(NAME, saved + ". The active project changed during processing.");
            return;
        }
        try {
            if (project != null) {
                var entry = addToProject(project, result.image());
                qupath.refreshProject();
                if (openResult && qupath.getImageData() == original)
                    qupath.openImageEntry(entry);
            } else if (openResult && qupath.getImageData() == original
                    && (!original.isChanged() || Commands.promptToSaveImageData(qupath, original, true))) {
                var data = openOutput(result.image());
                try {
                    qupath.getViewer().setImageData(data);
                } catch (Exception error) {
                    try {
                        data.getServer().close();
                    } catch (Exception closeError) {
                        error.addSuppressed(closeError);
                    }
                    throw error;
                }
            }
            Dialogs.showInfoNotification(NAME, saved);
        } catch (Exception error) {
            logger.warn("Could not add or display the corrected image", error);
            Dialogs.showWarningNotification(NAME, saved + ". QuPath could not add or display the corrected image.");
        }
    }

    static qupath.lib.projects.ProjectImageEntry<BufferedImage> addToProject(
            Project<BufferedImage> project, Path output) throws Exception {
        var data = openOutput(output);
        try (var server = data.getServer()) {
            var entry = project.addImage(server.getBuilder());
            try {
                entry.setImageName(output.getFileName().toString());
                entry.saveImageData(data);
                project.syncChanges();
                return entry;
            } catch (Exception error) {
                project.removeAllImages(List.of(entry), false);
                throw error;
            }
        }
    }

    private static ImageData<BufferedImage> openOutput(Path output) throws java.io.IOException {
        var data = new ImageData<>(ImageServers.buildServer(output.toUri()), ImageData.ImageType.FLUORESCENCE);
        data.setChanged(false);
        return data;
    }

    private static Path defaultOutput(ImageServer<BufferedImage> server, Project<BufferedImage> project) {
        var base = project == null ? null : Projects.getBaseDirectory(project);
        Path directory = base == null ? sourceDirectory(server) : base.toPath();
        directory = directory.resolve("ci-spectral-unmixing");
        var name = ServerTools.getDisplayableImageName(server)
                .replaceFirst("(?i)(\\.ome)?\\.[^.]+$", "")
                .replaceAll("[^\\p{L}\\p{N}._ -]", "_").strip();
        if (name.isEmpty())
            name = "Image";
        name = name.substring(0, Math.min(96, name.length())) + " - unmixed";
        for (int number = 1; ; number++) {
            var filename = name + (number == 1 ? "" : " (" + number + ")") + ".ome.tif";
            var output = directory.resolve(filename);
            if (!Files.exists(output) && !Files.exists(CISpectralUnmixing.reportPath(output)))
                return output;
        }
    }

    private static Path sourceDirectory(ImageServer<BufferedImage> server) {
        for (var uri : server.getURIs()) {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                try {
                    var parent = Path.of(uri).getParent();
                    if (parent != null)
                        return parent;
                } catch (IllegalArgumentException ignored) {
                    // Some servers attach series information to their file URIs.
                }
            }
        }
        return Path.of(System.getProperty("user.home"));
    }

    private static void showScript(QuPathGUI qupath) {
        var editor = qupath.getScriptEditor();
        if (editor == null)
            return;
        editor.showScript("CI Spectral Unmixing example.groovy", """
                import qupath.ext.cispectralunmixing.CISpectralUnmixing
                import java.nio.file.Path

                def server = getCurrentServer()
                // Channel indices are zero-based. Correct 10% bleed-through from channel 1 into 2.
                def options = CISpectralUnmixing.Options.manual(0, 1, 0.10, 0.0, true)
                // For data-driven multichannel fitting on the first Z/T plane:
                // def options = CISpectralUnmixing.Options.picasso([0, 1, 2], 1.0, 5, true)
                def base = PROJECT_BASE_DIR ?: System.getProperty('user.home')
                def output = Path.of(base, 'ci-spectral-unmixing', 'corrected.ome.tif')
                def result = CISpectralUnmixing.run(server, output, options, null, 0, 0)
                println result.image()
                println result.report()
                """);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Correct spectral bleed-through in fluorescence images using linear or PICASSO-style unmixing.";
    }

    @Override
    public Version getQuPathVersion() {
        return Version.parse("v0.7.0");
    }
}
