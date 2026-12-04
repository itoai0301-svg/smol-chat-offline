# SmolChat v4 fine-tuning and benchmarks

The existing Android source is unchanged. This folder adds the LoRA training notebook, Android-runtime evaluation recipe, and benchmark outputs. The app's bundled model has not been replaced.

| Test | Baseline | v4 |
| --- | ---: | ---: |
| Colab tool selection (v3 vs v4 adapter) | 38/94 (40.4%) | 77/94 (81.9%) |
| Colab frozen answers (v3 vs v4 adapter) | 111/145 (76.6%) | 112/145 (77.2%) |
| Compact runtime tool selection (stock app GGUF vs v4 GGUF) | 38/94 (40.4%) | 65/94 (69.1%) |
| Compact runtime frozen answers (stock app GGUF vs v4 GGUF) | 67/145 (46.2%) | 98/145 (67.6%) |

The compact benchmark ran with llama.cpp b6440 on a Colab CPU using simulated Android readings, not on a handset or installed APK. The compared GGUFs are essentially the same size (270,590,880 and 270,590,400 bytes) but do not use identical tensor quantization layouts. The release GGUF was rebuilt from the trained adapter after a runtime reset. Its SHA-256 is recorded in android-benchmark.json; the original benchmark binary's hash was not captured. The published scores describe the original run.

## Reproduce

1. Open SmolChat-T4-LoRA-v4.ipynb in Colab with a T4 GPU. Provide the original v3 results ZIP (including the adapter and benchmark comparisons); the notebook verifies its SHA-256.
2. Training uses the pinned SmolLM2-360M-Instruct model, the v3 adapter as initialization, one epoch, and a fresh optimizer. It corrects storage fit labels and adds training-only routing cases. The embedded splits are kept separate for scoring.
3. Run the final optional cell to build the compact GGUF and evaluate both models with the pinned native runtime. See colab-benchmark.json and android-benchmark.json for aggregate results. The JSONL files contain per-case Colab comparisons.

## Model attribution

The model weights are derived from [HuggingFaceTB/SmolLM2-360M-Instruct](https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct), revision a10cc1512eabd3dde888204e902eca88bddb4951, under Apache License 2.0. SmolChat adds a LoRA fine-tune; the Android-format model merges that adapter and quantizes the result. See MODEL-LICENSE.txt.
