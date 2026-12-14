---
name: qupath-ci-spectral-unmixing
description: Apply fluorescence bleed-through correction to multichannel images.
---

# Spectral Unmixing

Use `UNMIX` with at least two compatible channels. Use the native window to select manual coefficients, correlation or PICASSO-style fitting, channel ordering and negative clipping. A workflow fits automatic coefficients on the first plane and applies them to all Z/T planes. Corrected images and fitting reports are saved with the run.

## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#spectral-unmixing

- UNMIX (IMAGES → IMAGES) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-unmix
