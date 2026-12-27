# CI Spectral Unmixing for QuPath

Use one XY tile per small OME-Zarr plane and bounded tiles and pyramid levels on larger images. CI Workflow 0.1.19 groups channels and Z after writing. [Storage guide](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#compact-storage)

[QuPath CI catalog and documentation](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/)

Correct fluorescence bleed-through from **Extensions > CI Spectral Unmixing > Run Unmixing**. The extension runs in QuPath 0.7.0 with the bundled Java and Bio-Formats. It uses the same green menu badge and JavaFX workspace style as the other Cellular Imaging extensions.

## Install

Download the extension JAR from [Releases](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-spectral-unmixing/releases). Drag the JAR onto QuPath, accept the extension installation prompt, and restart QuPath if requested. Open a fluorescence image with at least two separate channels. Import ImageJ hyperstacks with Bio-Formats so their channel axis is retained.

## Run unmixing

Unmixing writes all time points and Z slices. In CI Workflow, it can read images written by earlier steps, including OME-Zarr output from CI Denoise or Image Preparation.

| Method | Inputs | Correction |
| --- | --- | --- |
| Linear · manual coefficients | Source, target, and bleed-through coefficient in each direction. | Subtract source bleed-through from the target. For bleed-through in both directions, invert the two-channel mixing matrix. |
| Linear · estimate by correlation | Source, target, maximum coefficient, and a fitting area. | Estimate one source-to-target coefficient from the bounded slope that minimizes residual Pearson correlation. |
| PICASSO-style · mutual information | Two or more channels, maximum coefficient per update, maximum sweeps, and a fitting area. | Fit sequential pairwise subtractions by minimizing histogram-based mutual information. |

Enter coefficients in raw intensity units. A source-to-target coefficient of 0.10 means that 10 source intensity units contribute 1 unit to the measured target. Use zero for any direction you want to leave uncorrected.

For automatic fitting, the default fitting area is the Z slice and timepoint currently displayed. To fit inside an annotation, select an area annotation before opening the dialog and enable **Fit inside the selected area annotation**. The extension uses the annotation's Z/timepoint and excludes pixels outside the annotation. Large fitting areas are downsampled to approximately 65,536 pixels when their dimensions allow. Fit on a representative area with limited true co-localization. True biological co-localization and spectral bleed-through can both produce statistical dependence, so compare the result against single-label controls before quantitative use.

The fitted transform is shared across all Z slices and timepoints and applied to full-resolution pixels. For large images, the export contains a multiresolution pyramid. The float32 OME-TIFF retains the channel order, labels, colors, supported spatial calibration and Z/T dimensions. Negative clipping is optional and applies to channels modified by the transform. The adjacent JSON records the selected options, fitting plane and geometry, sample count and coefficients. Matrix rows refer to output channels and columns to input channels, both in original channel order. QuPath adds the corrected image as a separate entry when a project is open.

The menu item **Open example Groovy script** shows how to run the same export from QuPath's script editor.

## Build and test

Use JDK 25 and the included Gradle wrapper.

```sh
./gradlew build
```

The extension JAR is produced in `build/libs/`. To use the dependencies bundled with an installed QuPath (for example, if Maven resolution is unavailable), pass the folder containing QuPath's JARs.

```powershell
.\gradlew.bat build "-PqupathAppDir=C:/QuPath-v0.7.0-Windows/app"
```

The automated tests cover linear inversion, bounded coefficient estimation, synthetic bleed-through, cancellation and reopening float32 OME-TIFF pyramids with all Z/T planes. To run the optional validation with real images:

1. Download `PICASSO.zip` and extract the `2-color unmixing validation` and `3-color unmixing validation` folders from its `PICASSO` directory. Each test reads the published `Before unmixing.tif`. The dataset remains available from [Figshare](https://doi.org/10.6084/m9.figshare.19596682.v1).
2. Run the test task with `-PpicassoDataDir` pointing to the directory that contains those two folders.

```powershell
.\gradlew.bat test "-PqupathAppDir=C:/QuPath-v0.7.0-Windows/app" "-PpicassoDataDir=C:/datasets/PICASSO"
```

The two-channel case exercises correlation-based correction and the three-channel case exercises PICASSO-style fitting. Both check export and reopening in Bio-Formats and compare pairwise channel correlations before and after correction. The correlation checks measure dependence on these fixtures. They do not establish equivalence to the published unmixing results.

## Origin and licensing

The extension is distributed under **GPL-3.0-or-later**. The linear formulas, coefficient estimation and iterative mutual-information method are adapted from Fabrizio Musacchio's [Spectral Unmixing](https://github.com/FabrizioMusacchio/Spectral_Unmixing), also GPL-3.0-or-later. The QuPath implementation fits on a sampled plane and uses a deterministic bounded search and additional checks on negativity and signal retention. The PICASSO-style method is based on the pairwise algorithm in Spectral Unmixing, with the original PICASSO criterion from [Seo et al., Nature Communications 13, 2475 (2022)](https://doi.org/10.1038/s41467-022-30168-z).

See [LICENSE](LICENSE) and [THIRD_PARTY.md](THIRD_PARTY.md) for the pinned source, citations, CI interface credits and CC BY 4.0 test dataset attribution.

## CI Workflow

CI Workflow uses the extension's processing settings and runs the step on the
complete set of images routed to it. Install the workflow extension alongside
this build to use the step. [CI Workflow](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-workflow)

## Global detector background

Each selected channel can have a constant electronic or background offset. With measured vector y, baseline b and unmixing matrix M, the corrected vector is M(y − b) + b by default. Select **Remove the background from the output** for M(y − b). Unselected channels pass through unchanged. If enabled, clipping occurs after correction. The JSON report records backgroundByChannel, outputIntercept and unmixingMatrix in full image channel order. To replay it, compute M y + outputIntercept before clipping.

* New dialogs start with the first percentile of each channel on the sampled fitting plane. An image or ROI without dark pixels can give a biased estimate. Confirm with dark or single-label controls.
* Known offsets are entered in raw intensity units per selected channel. Manual coefficients, correlation and PICASSO use the same offset handling.
* None preserves older workflow and Java settings. One baseline per selected channel is held constant across tiles, Z and time. Spatial shading, bleaching and changes in detector offset over time need separate correction.

A constant baseline does not change the correlation slope, but it does change the subtraction. For 25% cross-talk and a source baseline of 100, raw subtraction removes 25 excess units from the target. For Java use options.withBackground(CISpectralUnmixing.Background.MANUAL, List.of(100.0,50.0), 1, false).

## Workflow review in 0.1.6

Review validation in the output JSON. For each ordered channel pair it reports offsets, sample count, slopes before and after the affine correction against the same source channel, and the percentage of corrected target samples clipped at zero. The same fitting plane is used for both slopes. Constant sources have undefined slopes. Real co-localization also affects these statistics. Use single-stain controls to evaluate bleed-through. CI Workflow 0.1.45 shows the first eight pairs in Inspect.
