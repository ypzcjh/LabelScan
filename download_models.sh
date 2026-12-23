#!/usr/bin/env bash
# 下载离线 PP-OCRv4 rec 小模型与字典到 app/src/main/assets/ocr/
# 纯 Apache-2.0，无 Key、无联网推理需求；CI 打包时也会执行同样步骤。
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)/app/src/main/assets/ocr"
mkdir -p "$DIR"
curl -L --fail --retry 3 -o "$DIR/rec.onnx" \
  "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv4/rec/ch_PP-OCRv4_rec_mobile.onnx"
echo "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b  $DIR/rec.onnx" | sha256sum -c -
curl -L --fail --retry 3 -o "$DIR/keys.txt" \
  "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/paddle/PP-OCRv4/rec/ch_PP-OCRv4_rec_mobile/ppocr_keys_v1.txt"
echo "OK: $DIR/rec.onnx + keys.txt"
