"""Local smoke test for the bundled classifier. Inputs are never uploaded."""
from pathlib import Path
import sys
from time import perf_counter_ns
from zipfile import ZipFile

from ai_edge_litert.interpreter import Interpreter
import numpy as np
from PIL import Image, ImageOps


def main(paths):
    model = Path(__file__).resolve().parents[1] / "app/src/main/assets/food.task"
    with ZipFile(model) as z:
        labels = z.read("labels_without_background.txt").decode().splitlines()
    engine = Interpreter(model_path=str(model), num_threads=1)
    engine.allocate_tensors()
    inp, = engine.get_input_details()
    out, = engine.get_output_details()
    assert list(inp["shape"]) == [1,224,224,3] and inp["dtype"] == np.uint8
    assert len(labels) == out["shape"][-1]
    scale, zero = out["quantization"]
    for path in paths:
        with Image.open(path) as image:
            data = np.asarray(ImageOps.fit(image.convert("RGB"), (224,224)))[None]
        engine.set_tensor(inp["index"], data)
        elapsed = []
        for _ in range(12):
            start = perf_counter_ns()
            engine.invoke()
            elapsed.append((perf_counter_ns()-start)/1e6)
        scores = (engine.get_tensor(out["index"])[0].astype(float)-zero)*scale
        print(Path(path).name, [(labels[i], round(scores[i],3)) for i in scores.argsort()[-3:][::-1]],
              "warm median ms", round(float(np.median(elapsed[2:])),2))


if __name__ == "__main__":
    main(sys.argv[1:])
