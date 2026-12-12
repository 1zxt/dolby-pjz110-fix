package androidx.compose.runtime;
public abstract class ProvidableCompositionLocal<T> extends CompositionLocal<T> {
public final ProvidedValue<T> provides(T value){return null;}
}
