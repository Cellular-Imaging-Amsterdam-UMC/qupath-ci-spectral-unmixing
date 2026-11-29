/*
 * Badge styling and Windows icon integration adapted from CI Deconvolve.
 * See THIRD_PARTY.md and licenses/CI-Deconvolve.txt.
 */
package qupath.ext.cispectralunmixing;

import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineCap;
import javafx.stage.Stage;
import qupath.lib.common.GeneralTools;

import java.util.List;

final class UnmixingIcons {
    private static final List<Image> ICONS = List.of(draw(16), draw(32), draw(48), draw(64));

    private UnmixingIcons() {}

    static ImageView view(int size) {
        return new ImageView(size == 16 ? ICONS.getFirst() : ICONS.get(1));
    }

    static void apply(Stage stage) {
        stage.getIcons().setAll(ICONS);
        if (GeneralTools.isWindows()) {
            Platform.runLater(() -> {
                if (stage.isShowing())
                    WindowsCaptionIcon.apply(stage.getTitle(), ICONS.getFirst(), ICONS.get(1));
            });
        }
    }

    private static Image draw(int size) {
        var canvas = new Canvas(size, size);
        var graphics = canvas.getGraphicsContext2D();
        graphics.scale(size / 48.0, size / 48.0);
        graphics.setFill(new LinearGradient(0, 0, 48, 48, false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#237f6a")), new Stop(1, Color.web("#10483f"))));
        graphics.fillRoundRect(0, 0, 48, 48, 11, 11);
        graphics.setLineWidth(3.5);
        graphics.setLineCap(StrokeLineCap.ROUND);

        // An overlapping signal separates into three spectral channels.
        graphics.setStroke(Color.web("#c4f4d4"));
        graphics.strokeLine(8, 24, 18, 24);
        graphics.setStroke(Color.web("#9ee3c0"));
        graphics.strokeLine(18, 24, 36, 12);
        graphics.setStroke(Color.web("#f3ffe9"));
        graphics.strokeLine(18, 24, 36, 24);
        graphics.setStroke(Color.web("#64ccbf"));
        graphics.strokeLine(18, 24, 36, 36);
        var snapshot = new SnapshotParameters();
        snapshot.setFill(Color.TRANSPARENT);
        return canvas.snapshot(snapshot, null);
    }
}
