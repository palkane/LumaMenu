package dev.lumamenu;

import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * The server's own {@code com.mojang.math.MatrixUtil.svdDecompose}, the decomposition vanilla uses for display
 * transformations, so sent transforms match what the server itself would send. Every Paper/Leaf 26.3 server ships
 * it; it is bound here once so that compiling LumaMenu needs only the public Paper API.
 */
final class ServerMath {
    private static final MethodHandle SVD;
    static {
        try {
            Class<?> util = Class.forName("com.mojang.math.MatrixUtil", true, ServerMath.class.getClassLoader());
            SVD = MethodHandles.publicLookup().findStatic(util, "svdDecompose", MethodType.methodType(void.class,
                Matrix4fc.class, Vector3f.class, Quaternionf.class, Vector3f.class, Quaternionf.class));
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private ServerMath() {}

    /** {@code matrix} = translation · left · scale · right. */
    static void svdDecompose(Matrix4fc matrix, Vector3f translation, Quaternionf left, Vector3f scale, Quaternionf right) {
        try {
            SVD.invokeExact(matrix, translation, left, scale, right);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }
}
