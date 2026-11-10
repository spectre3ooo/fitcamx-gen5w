package androidx.lifecycle;

/**
 * Compile-time stub for d8 only (passed with --classpath, never packaged). The prebuilt
 * libvlc.jar has a DisplayManager$1 implementing this androidx interface; that code path
 * is not used by this app, but d8 needs the type to desugar interface methods.
 */
public interface Observer<T> {
    void onChanged(T t);
}
