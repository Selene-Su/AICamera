#!/usr/bin/env python3
"""Compare original and static-shape-signature models on identical CPU tensors.

Requires the isolated TensorFlow CPU environment in tools/adaptive_lut/environment.lock.txt.
This script only reads model files and writes numerical evidence; it never modifies weights.
"""
from pathlib import Path
import os
os.environ.setdefault('CUDA_VISIBLE_DEVICES', '-1')
os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
import json
import hashlib
import numpy as np
import tensorflow as tf
from PIL import Image
from static_shapes import Model
ROOT = Path(__file__).resolve().parents[2]
BASELINES = Path(__file__).resolve().parent / 'baselines'
MODELS = [
    ('nima', BASELINES / 'nima_aesthetic_upstream_fp16.tflite', ROOT/'app/src/main/assets/nima_aesthetic_fp16.tflite'),
    ('embedding', BASELINES / 'mobilenet_v3_small_upstream.tflite', ROOT/'app/src/main/assets/models/mobilenet_v3_small_embedding.tflite'),
]


def fixtures():
    image = np.asarray(Image.open(ROOT/'app/src/androidTest/assets/runtime/grace_hopper.jpg').convert('RGB').resize((224,224), Image.Resampling.BILINEAR), np.float32)
    yield 'public_domain_grace_hopper', image[None]/127.5-1
    y,x = np.mgrid[0:224,0:224]
    chart = np.stack([x*255/223, y*255/223, (x*17+y*23)%256],axis=-1).astype(np.float32)
    yield 'rgb_chart', chart[None]/127.5-1
    for seed in range(3):
        pixels = np.random.default_rng(seed).integers(0,256,(1,224,224,3)).astype(np.float32)
        yield f'random_{seed}', pixels/127.5-1
    yield 'zero_tensor', np.zeros((1,224,224,3),np.float32)


def setup(path):
    model = tf.lite.Interpreter(model_path=str(path),num_threads=2)
    model.allocate_tensors()
    return model, model.get_input_details()[0], model.get_output_details()[0]


def main():
    reports=[]
    data=list(fixtures())
    for name,old,new in MODELS:
        a,ai,ao=setup(old);b,bi,bo=setup(new)
        raw_a=old.read_bytes();raw_b=new.read_bytes()
        assert Model(raw_a).buffer_checksums()==Model(raw_b).buffer_checksums()
        assert np.array_equal(ai['shape'],bi['shape']) and np.array_equal(ao['shape'],bo['shape'])
        results=[]
        for fixture,tensor in data:
            a.set_tensor(ai['index'],tensor);b.set_tensor(bi['index'],tensor)
            a.invoke();b.invoke()
            first=a.get_tensor(ao['index']);second=b.get_tensor(bo['index'])
            error=float(np.max(np.abs(first-second)))
            results.append({'fixture':fixture,'outputElements':int(first.size),'maxAbsDifference':error,
                'bitwiseEqual':bool(np.array_equal(first.view(np.uint8),second.view(np.uint8))),
                'originalOutputSha256':hashlib.sha256(first.tobytes()).hexdigest(),
                'staticOutputSha256':hashlib.sha256(second.tobytes()).hexdigest()})
            assert np.isfinite(first).all() and np.isfinite(second).all()
            assert error==0.0, (name,fixture,error)
        reports.append({'model':name,'original':str(old.relative_to(ROOT)),'static':str(new.relative_to(ROOT)),
            'originalSha256':hashlib.sha256(raw_a).hexdigest(),'staticSha256':hashlib.sha256(raw_b).hexdigest(),
            'allModelBuffersIdentical':True,'originalInputShapeSignature':ai['shape_signature'].tolist(),
            'staticInputShapeSignature':bi['shape_signature'].tolist(),'inputConcreteShape':ai['shape'].tolist(),
            'originalOutputShapeSignature':ao['shape_signature'].tolist(),'staticOutputShapeSignature':bo['shape_signature'].tolist(),
            'cases':results,'maxAbsDifference':max(r['maxAbsDifference'] for r in results),'passed':True})
    result={'framework':f'TensorFlow CPU {tf.__version__}, XNNPACK, 2 threads','dtype':'float32 IO',
        'scope':'identical preprocessed tensors; graph-buffer checksum audit plus CPU output parity. No model file is modified.',
        'models':reports,'allPassed':True}
    path=ROOT/'artifacts/model-adaptation/static-shape-cpu-parity.json'
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps(result,indent=2))


if __name__=='__main__':main()
