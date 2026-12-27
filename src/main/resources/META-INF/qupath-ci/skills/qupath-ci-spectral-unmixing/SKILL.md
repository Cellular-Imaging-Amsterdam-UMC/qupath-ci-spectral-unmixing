---
name: qupath-ci-spectral-unmixing
description: Apply fluorescence bleed-through correction to multichannel images.
---

# Spectral Unmixing

Use `UNMIX` with at least two compatible channels. Use the native window to select manual coefficients, correlation or PICASSO-style fitting, channel ordering and negative clipping. A workflow fits automatic coefficients on the first plane and applies them to all Z/T planes. Corrected images and fitting reports are saved with the run.

## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#spectral-unmixing

- UNMIX (IMAGES → IMAGES) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-unmix

Use background NONE for legacy behaviour, MANUAL for offsets in selected channel order, or PERCENTILE for a low percentile from 0 to 50 (new dialogs use 1). The offsets list must match channels for MANUAL. removeBackground defaults to false. Prefer verified detector offsets when the fitting plane contains no background. Inspect backgroundByChannel and outputIntercept in the report. Correlation between true biological signals can bias automatic fits.

## Workflow review in 0.1.6

Review validation in the output JSON. For each ordered channel pair it reports offsets, sample count, slopes before and after the affine correction against the same source channel, and the percentage of corrected target samples clipped at zero. The same fitting plane is used for both slopes. Constant sources have undefined slopes. Real co-localization also affects these statistics. Use single-stain controls to evaluate bleed-through. CI Workflow 0.1.45 shows the first eight pairs in Inspect.
