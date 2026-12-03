package com.example.ai_camera.ai.runtime;

import android.content.Context;
import com.google.ai.edge.litert.Accelerator;
import com.google.ai.edge.litert.CompiledModel;
import com.google.ai.edge.litert.Environment;
import com.google.ai.edge.litert.TensorBuffer;
import com.google.ai.edge.litert.TensorType;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Uses the official Java overloads and keeps vendor-specific buffer and environment
 * types inside the runtime adapter. All inputs and outputs crossing this boundary
 * are application-owned primitives; native buffers remain thread confined.
 */
public final class CompiledModelBridge implements AutoCloseable {
    private Environment environment;
    private CompiledModel compiled;
    private List<TensorBuffer> inputs = Collections.emptyList();
    private List<TensorBuffer> outputs = Collections.emptyList();

    public static CompiledModelBridge create(Context context, String backend, String assetPath,
            String inputName, List<Integer> expectedShape) throws Exception {
        CompiledModelBridge bridge = new CompiledModelBridge();
        try {
            Map<Environment.Option, String> options = new HashMap<>();
            if (backend.equals("QNN_HTP")) {
                options.put(Environment.Option.CompilerPluginLibraryDir, context.getApplicationInfo().nativeLibraryDir);
                options.put(Environment.Option.DispatchLibraryDir, context.getApplicationInfo().nativeLibraryDir);
            }
            bridge.environment = Environment.create(context, options);
            Accelerator accelerator = backend.equals("GPU") ? Accelerator.GPU :
                    backend.equals("QNN_HTP") ? Accelerator.NPU : Accelerator.CPU;
            if (!bridge.environment.getAvailableAccelerators().contains(accelerator)) {
                throw new IllegalStateException(backend + " accelerator unavailable in environment");
            }
            CompiledModel.Options modelOptions = new CompiledModel.Options(accelerator);
            modelOptions.setCpuOptions(new CompiledModel.CpuOptions(2, null, null));
            bridge.compiled = CompiledModel.create(context.getAssets(), assetPath, modelOptions, bridge.environment);
            if (inputName != null) {
                TensorType type = bridge.compiled.getInputTensorType(inputName, "");
                if (type.getElementType() != TensorType.ElementType.FLOAT || type.getLayout() == null ||
                        !type.getLayout().getDimensions().equals(expectedShape)) {
                    throw new IllegalStateException("Model input contract mismatch: " + type);
                }
            }
            bridge.inputs = bridge.compiled.createInputBuffers();
            bridge.outputs = bridge.compiled.createOutputBuffers();
            if (bridge.inputs.size() != 1 || bridge.outputs.size() != 1) {
                throw new IllegalStateException("Only one-input/one-output visual models are admitted");
            }
            return bridge;
        } catch (Throwable failure) {
            bridge.close();
            if (failure instanceof Exception) throw (Exception) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException(failure);
        }
    }

    public float[] run(float[] input) {
        try {
            inputs.get(0).writeFloat(input);
            compiled.run(inputs, outputs);
            return outputs.get(0).readFloat(); // synchronizes asynchronous device execution
        } catch (Exception failure) {
            throw new IllegalStateException("LiteRT inference or output synchronization failed", failure);
        }
    }

    @Override public void close() {
        for (TensorBuffer buffer : inputs) { try { buffer.close(); } catch (Exception ignored) { } }
        for (TensorBuffer buffer : outputs) { try { buffer.close(); } catch (Exception ignored) { } }
        inputs = Collections.emptyList(); outputs = Collections.emptyList();
        try { if (compiled != null) compiled.close(); } catch (Exception ignored) { }
        compiled = null;
        try { if (environment != null) environment.close(); } catch (Exception ignored) { }
        environment = null;
    }
}
