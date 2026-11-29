# Third-party notices

## Spectral Unmixing

Fabrizio Musacchio, [Spectral Unmixing](https://github.com/FabrizioMusacchio/Spectral_Unmixing), GPL-3.0-or-later. The extension adapts code and formulas from [commit 261bad628dce141fb8e2fb243854b56f3e8124c5](https://github.com/FabrizioMusacchio/Spectral_Unmixing/tree/261bad628dce141fb8e2fb243854b56f3e8124c5).

- `spectral_unmixing/unmixing.py` provides the two-channel measurement model and bidirectional inverse.
- `spectral_unmixing/estimation.py` provides residual-correlation fitting, histogram-based mutual information and iterative pairwise subtraction with a cumulative unmixing matrix.
- `spectral_unmixing/picasso_impl.py` informs the candidate negativity check. The Java implementation also checks retained positive signal.

The algorithms were adapted to Java. The bounded correlation fit uses the closed-form slope with an intercept, and PICASSO-style fitting uses a bounded multiscale grid search and a common fitting plane for the stack. The Java implementation applies the transform to tiled QuPath image data and writes OME-TIFF with a JSON report. The accompanying GPL text is in [LICENSE](LICENSE).

Software archive [Zenodo DOI 10.5281/zenodo.20933784](https://doi.org/10.5281/zenodo.20933784). Preferred paper citation from upstream: Fabrizio Musacchio and Martin Fuhrmann, *Spectral Unmixing: A modular and reproducible Python package for directed and blind spectral unmixing in multidimensional microscopy stacks*, bioRxiv (2026), [DOI 10.64898/2026.07.06.736825](https://doi.org/10.64898/2026.07.06.736825).

## Cellular Imaging interface

The JavaFX stylesheet, green badge design and Windows caption icon integration follow [CI Deconvolve for QuPath](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-deconvolve) and [CI Denoise for QuPath](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-denoise). The applicable MIT notice for the adapted material is included in [licenses/CI-Deconvolve.txt](licenses/CI-Deconvolve.txt), © 2024–2025 Cellular Imaging, Amsterdam UMC.

## PICASSO publication and test data

Junyoung Seo, Yeonbo Sim, Jeewon Kim, Hyunwoo Kim, In Cho, Hoyeon Nam, Young-Gyu Yoon and Jae-Byum Chang. *PICASSO allows ultra-multiplexed fluorescence imaging of spatially overlapping proteins without reference spectra measurements*. Nature Communications 13, 2475 (2022), [DOI 10.1038/s41467-022-30168-z](https://doi.org/10.1038/s41467-022-30168-z).

The optional tests use two original input TIFFs from `PICASSO.zip`, version 1. The archive is credited to the authors above and licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The tests extract the original files from the [Figshare deposit](https://doi.org/10.6084/m9.figshare.19596682.v1) and generate new images for the comparisons. The TIFFs are fetched separately from the extension.
