package androidx.compose.runtime;
public interface Composer {
<T> T consume(CompositionLocal<T> k);
void startProvider(ProvidedValue<?> value);
void endProvider();
}
