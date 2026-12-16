/* SPDX-License-Identifier: GPL-3.0-or-later */
package qupath.ext.cispectralunmixing;

import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import qupath.ext.cispectralunmixing.CISpectralUnmixing.Method;
import qupath.ext.cispectralunmixing.CISpectralUnmixing.Background;
import qupath.ext.cispectralunmixing.CISpectralUnmixing.Options;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ServerTools;
import qupath.lib.objects.PathObject;
import qupath.lib.roi.interfaces.ROI;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

final class UnmixingDialog {
    private static final ButtonType RUN = new ButtonType("Run Unmixing", ButtonBar.ButtonData.OK_DONE);
    private final QuPathGUI qupath;
    private final String imageName;
    private final List<Channel> channels;
    private final ROI selectedRoi;
    private final int currentZ, currentT;

    private final ComboBox<Method> method = new ComboBox<>();
    private final ComboBox<Channel> source = new ComboBox<>(), target = new ComboBox<>();
    private final TextField forward = new TextField(), reverse = new TextField("0");
    private final TextField limit = new TextField("1.0"), sweeps = new TextField("5");
    private final TextField output = new TextField();
    private final CheckBox clip = new CheckBox("Clip negative values in corrected channels");
    private final CheckBox useRoi = new CheckBox("Fit inside the selected area annotation");
    private final CheckBox openResult = new CheckBox("Open the corrected image");
    private final List<CheckBox> picassoChannels = new ArrayList<>();
    private final Label fitPlane = new Label();
    private final ComboBox<Background> background = new ComboBox<>();
    private final TextField percentile = new TextField("1");
    private final List<TextField> offsets = new ArrayList<>();
    private final CheckBox removeBackground = new CheckBox("Remove the background from the output");
    private boolean workflowMode;
    private Options workflowOptions;

    UnmixingDialog(QuPathGUI qupath, ImageData<BufferedImage> data, Path defaultOutput) {
        this.qupath = qupath;
        var server = data.getServer();
        imageName = ServerTools.getDisplayableImageName(server);
        var metadataChannels = server.getMetadata().getChannels();
        channels = new ArrayList<>(metadataChannels.size());
        for (int i = 0; i < metadataChannels.size(); i++)
            channels.add(new Channel(i, metadataChannels.get(i).getName()));
        var selected = data.getHierarchy().getSelectionModel().getSelectedObject();
        selectedRoi = selected != null && selected.isAnnotation() ? area(selected) : null;
        currentZ = qupath.getViewer().getZPosition();
        currentT = qupath.getViewer().getTPosition();
        output.setText(defaultOutput.toString());
    }

    private static ROI area(PathObject object) {
        var roi = object.getROI();
        return roi != null && roi.isArea() ? roi : null;
    }

    void forWorkflow(Options options) {
        workflowMode = true;
        workflowOptions = options;
    }

    Optional<Request> show() {
        return show(qupath.getStage());
    }

    Optional<Request> show(javafx.stage.Window owner) {
        var dialog = CiUi.<Request>dialog();
        dialog.initOwner(owner);
        if (owner != qupath.getStage()) dialog.initModality(javafx.stage.Modality.NONE);
        dialog.setTitle(CISpectralUnmixingExtension.NAME);
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        style(pane);
        pane.setHeader(header(imageName));
        pane.getButtonTypes().addAll(RUN, ButtonType.CANCEL);

        method.getItems().setAll(Method.values());
        method.setValue(Method.MANUAL);
        source.getItems().setAll(channels);
        source.setValue(channels.getFirst());
        target.getItems().setAll(channels);
        target.setValue(channels.get(1));
        for (var box : List.of(method, source, target))
            box.setMaxWidth(Double.MAX_VALUE);
        for (var field : List.of(forward, reverse, limit, sweeps))
            field.setPrefColumnCount(8);
        var methodGrid = new GridPane(10, 7);
        row(methodGrid, 0, "Method", method);
        var linearGrid = new GridPane(10, 7);
        row(linearGrid, 0, "Source channel", source);
        row(linearGrid, 1, "Target channel", target);
        forward.setPromptText("e.g. 0.10");
        var manualGrid = new GridPane(10, 7);
        row(manualGrid, 0, "Source → target", forward);
        row(manualGrid, 1, "Target → source", reverse);
        var picassoGrid = new TilePane(10, 6);
        picassoGrid.setPrefColumns(3);
        picassoGrid.setPrefTileWidth(170);
        for (Channel channel : channels) {
            var check = new CheckBox(channel.toString());
            check.setSelected(true);
            check.setWrapText(true);
            picassoChannels.add(check);
        }
        picassoGrid.getChildren().setAll(picassoChannels);
        var picassoSection = new VBox(5, new Label("Channels to unmix"), picassoGrid);

        var fitGrid = new GridPane(10, 7);
        row(fitGrid, 0, "Maximum coefficient", limit);
        var sweepsGrid = new GridPane(10, 7);
        row(sweepsGrid, 0, "Maximum sweeps", sweeps);
        useRoi.setDisable(selectedRoi == null);
        useRoi.selectedProperty().addListener((observable, oldValue, newValue) -> updateFitPlane());
        updateFitPlane();
        var fit = card("Fitting plane", fitGrid, sweepsGrid, useRoi, fitPlane);
        background.getItems().setAll(Background.values());
        background.setId("unmix-background");
        background.setMaxWidth(Double.MAX_VALUE);
        background.setValue(Background.PERCENTILE);
        percentile.setId("unmix-percentile");
        removeBackground.setId("unmix-remove-background");
        var modeGrid = new GridPane(10,7);
        row(modeGrid,0,"Background",background);
        var percentGrid = new GridPane(10,7);
        row(percentGrid,0,"Percentile (%)",percentile);
        var manualOffsets = new GridPane(10,7);
        for (int i=0;i<channels.size();i++) {
            var field=new TextField("0");
            field.setId("unmix-offset-"+i);
            offsets.add(field);
        }
        var guidance = new Label();
        guidance.setWrapText(true);
        var correction=card("Detector offsets",modeGrid,percentGrid,manualOffsets,removeBackground,guidance);
        clip.setSelected(true);
        openResult.setSelected(true);
        var note = new Label();
        note.setWrapText(true);
        var methodCard = card("Unmixing", methodGrid, linearGrid, manualGrid, picassoSection, note, clip);
        Runnable updateMethod = () -> {
            var selected = method.getValue();
            visible(linearGrid, selected != Method.PICASSO);
            visible(manualGrid, selected == Method.MANUAL);
            visible(picassoSection, selected == Method.PICASSO);
            boolean auto = background.getValue()==Background.PERCENTILE;
            boolean custom = background.getValue()==Background.MANUAL;
            visible(fit,selected!=Method.MANUAL || auto);
            visible(fitGrid,selected!=Method.MANUAL);
            visible(percentGrid,auto);
            visible(manualOffsets,custom);
            visible(removeBackground,auto||custom);
            manualOffsets.getChildren().clear();
            if (custom) {
                var indices=selected==Method.PICASSO ? selectedChannels()
                        : java.util.stream.Stream.of(source.getValue(),target.getValue()).filter(java.util.Objects::nonNull)
                                .map(Channel::index).distinct().toList();
                for (int index:indices) row(manualOffsets,manualOffsets.getRowCount(),channels.get(index).toString(),offsets.get(index));
            }
            guidance.setText(auto ? "One estimate per channel and image, held constant across Z and time. Include dark pixels in the fitting area. Use known offsets for dense samples."
                    : custom ? "Enter the detector baseline in raw intensity units. Leave removal off to preserve the original baseline."
                    : "Use the original intensities. Suitable for background-corrected data.");
            visible(sweepsGrid, selected == Method.PICASSO);
            note.setText(switch (selected) {
                case MANUAL -> "Enter the bleed-through fraction in each direction. Use 0 for no correction in that direction.";
                case CORRELATION -> "Estimate source-to-target bleed-through by minimizing residual correlation.";
                case PICASSO -> "Estimate bleed-through between selected channels by minimizing mutual information.";
            });
        };
        background.valueProperty().addListener((o,b,v)->updateMethod.run());
        source.valueProperty().addListener((o,b,v)->updateMethod.run());
        target.valueProperty().addListener((o,b,v)->updateMethod.run());
        for(var box:picassoChannels) box.selectedProperty().addListener((o,b,v)->updateMethod.run());
        method.valueProperty().addListener((observable, oldValue, newValue) -> updateMethod.run());
        updateMethod.run();

        var browse = CiUi.button("Browse…");
        browse.setOnAction(event -> chooseOutput());
        HBox.setHgrow(output, Priority.ALWAYS);
        output.setAccessibleText("OME-TIFF output file");
        var outputTooltip = new Tooltip();
        outputTooltip.textProperty().bind(output.textProperty());
        output.setTooltip(outputTooltip);
        var destination = workflowMode
                ? card("Output", new Label("New Float32 OME-Zarr project image and JSON report"))
                : card("Output", new HBox(8, output, browse),
                        new Label("Float32 OME-TIFF and JSON report · All Z slices and timepoints"), openResult);
        var error = new Label();
        error.setWrapText(true);
        error.getStyleClass().add("unmixing-error");
        visible(error, false);
        var body = new VBox(8, methodCard, correction, fit, destination, error);
        body.getStyleClass().add("unmixing-body");
        var scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportWidth(600);
        scroll.setPrefViewportHeight(518);
        scroll.getStyleClass().add("unmixing-scroll");
        pane.setContent(scroll);
        dialog.setOnShown(event -> applyIcon(pane));

        var validated = new java.util.concurrent.atomic.AtomicReference<Request>();
        var runButton = pane.lookupButton(RUN);
        runButton.getStyleClass().add("unmixing-primary");
        runButton.addEventFilter(ActionEvent.ACTION, event -> {
            try {
                validated.set(request());
            } catch (IllegalArgumentException exception) {
                error.setText(exception.getMessage());
                visible(error, true);
                pane.applyCss();
                pane.layout();
                scroll.setVvalue(1);
                event.consume();
            }
        });
        dialog.setResultConverter(button -> button == RUN ? validated.get() : null);
        if (workflowMode) {
            visible(useRoi, false);
            openResult.setSelected(false);
            ((Button)pane.lookupButton(RUN)).setText("Save step");
            if (workflowOptions != null) {
                var saved = workflowOptions;
                method.setValue(saved.method());
                forward.setText(Double.toString(saved.forwardAlpha()));
                reverse.setText(Double.toString(saved.reverseAlpha()));
                limit.setText(Double.toString(saved.alphaLimit()));
                sweeps.setText(Integer.toString(saved.iterations()));
                clip.setSelected(saved.clipNegative());
                background.setValue(saved.background());
                percentile.setText(Double.toString(saved.percentile()));
                removeBackground.setSelected(saved.removeBackground());
                for(int i=0;i<saved.offsets().size();i++){
                    int index=saved.channels().get(i);
                    if(index>=0 && index<offsets.size()) offsets.get(index).setText(saved.offsets().get(i).toString());
                }
                if (saved.method() != Method.PICASSO && saved.channels().stream().allMatch(i -> i >= 0 && i < channels.size())) {
                    source.setValue(channels.get(saved.channels().getFirst()));
                    target.setValue(channels.get(saved.channels().get(1)));
                }
                for (int i = 0; i < picassoChannels.size(); i++)
                    picassoChannels.get(i).setSelected(saved.channels().contains(i));
            }
        }
        return dialog.showAndWait();
    }

    private void updateFitPlane() {
        if (workflowMode) {
            fitPlane.setText("Fit on the full image at the first Z slice and time point.");
            return;
        }
        var roi = useRoi.isSelected() ? selectedRoi : null;
        fitPlane.setText((roi == null ? "Fit on the whole image" : "Fit on the selected annotation")
                + " · Z " + ((roi == null ? currentZ : roi.getZ()) + 1)
                + " · Time " + ((roi == null ? currentT : roi.getT()) + 1));
    }

    private Request request() {
        var options = switch (method.getValue()) {
            case MANUAL -> Options.manual(source.getValue().index(), target.getValue().index(),
                    number(forward, "source-to-target coefficient"), number(reverse, "target-to-source coefficient"),
                    clip.isSelected());
            case CORRELATION -> Options.correlation(source.getValue().index(), target.getValue().index(),
                    number(limit, "maximum coefficient"), clip.isSelected());
            case PICASSO -> Options.picasso(selectedChannels(), number(limit, "maximum coefficient"),
                    iterationCount(), clip.isSelected());
        };
        var values=background.getValue()==Background.MANUAL
                ? options.channels().stream().map(c -> number(offsets.get(c),"background offset")).toList()
                : List.<Double>of();
        options=options.withBackground(background.getValue(),values,
                background.getValue()==Background.PERCENTILE ? number(percentile,"percentile") : 1,removeBackground.isSelected());
        if (options.method() == Method.MANUAL)
            UnmixingMath.linear(2, 0, 1, options.forwardAlpha(), options.reverseAlpha());
        if (output.getText().isBlank())
            throw new IllegalArgumentException("Choose a location for the output OME-TIFF.");
        var path = Path.of(output.getText().strip()).toAbsolutePath().normalize();
        var report = CISpectralUnmixing.reportPath(path);
        if (Files.exists(path) || Files.exists(report))
            throw new IllegalArgumentException("The output image or JSON report already exists. Choose a new file name.");
        var roi = (options.method() != Method.MANUAL || options.background()==Background.PERCENTILE) && useRoi.isSelected() ? selectedRoi : null;
        return new Request(path, options, roi, roi == null ? currentZ : roi.getZ(), roi == null ? currentT : roi.getT(),
                openResult.isSelected());
    }

    private static double number(TextField field, String name) {
        try {
            return Double.parseDouble(field.getText().strip());
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Enter a number for the " + name + ".");
        }
    }

    private int iterationCount() {
        try {
            return Integer.parseInt(sweeps.getText().strip());
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Enter a whole number for maximum sweeps.");
        }
    }

    private List<Integer> selectedChannels() {
        var selected = new ArrayList<Integer>();
        for (int i = 0; i < picassoChannels.size(); i++) {
            if (picassoChannels.get(i).isSelected())
                selected.add(channels.get(i).index());
        }
        return selected;
    }

    private void chooseOutput() {
        var chooser = new FileChooser();
        chooser.setTitle("Save corrected OME-TIFF");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("OME-TIFF", "*.ome.tif", "*.ome.tiff"));
        try {
            var path = Path.of(output.getText()).toAbsolutePath();
            if (path.getFileName() != null)
                chooser.setInitialFileName(path.getFileName().toString());
            var directory = path.getParent();
            while (directory != null && !Files.isDirectory(directory))
                directory = directory.getParent();
            if (directory != null)
                chooser.setInitialDirectory(directory.toFile());
        } catch (IllegalArgumentException ignored) {
            // The picker can replace an invalid typed path.
        }
        var file = chooser.showSaveDialog(output.getScene().getWindow());
        if (file != null)
            output.setText(file.getAbsolutePath());
    }

    static void style(DialogPane pane) {
        pane.getStyleClass().add("ci-unmixing");
        pane.getStylesheets().add(UnmixingDialog.class.getResource("workspace.css").toExternalForm());
    }

    static HBox header(String context) {
        var title = new Label(CISpectralUnmixingExtension.NAME);
        title.getStyleClass().add("unmixing-title");
        var subtitle = new Label(context);
        subtitle.setWrapText(true);
        subtitle.getStyleClass().add("unmixing-context");
        var labels = new VBox(4, title, subtitle);
        HBox.setHgrow(labels, Priority.ALWAYS);
        var header = new HBox(10, UnmixingIcons.view(32), labels, CiGuide.help());
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("unmixing-header");
        return header;
    }

    static void applyIcon(DialogPane pane) {
        if (pane.getScene().getWindow() instanceof Stage stage)
            UnmixingIcons.apply(stage);
    }

    private static VBox card(String title, Node... content) {
        var heading = new Label(title);
        heading.getStyleClass().add("unmixing-card-heading");
        var card = new VBox(7, heading);
        card.getChildren().addAll(Arrays.asList(content));
        card.getStyleClass().add("unmixing-card");
        return card;
    }

    private static void row(GridPane grid, int row, String name, Node input) {
        var label = new Label(name);
        label.setLabelFor(input);
        label.setMinWidth(148);
        GridPane.setHgrow(input, Priority.ALWAYS);
        grid.addRow(row, label, input);
    }

    private static void visible(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    record Request(Path output, Options options, ROI fitRoi, int z, int t, boolean openResult) {}

    private record Channel(int index, String name) {
        @Override
        public String toString() {
            return (index + 1) + " · " + name;
        }
    }
}
