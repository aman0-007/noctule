package io.github.aman0007.noctule.reactnative;

import androidx.annotation.NonNull;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReadableMap;
import io.github.aman0007.noctule.android.bridge.NoctuleBridge;
import org.json.JSONObject;

/** Connects the JavaScript code to {@link NoctuleBridge}. */
public final class NoctuleModule extends NativeNoctuleSpec {
  private final NoctuleBridge bridge;

  public NoctuleModule(ReactApplicationContext context) {
    super(context);
    // JSON, so that the nested maps need no conversion here and empty fields read as undefined there.
    bridge = new NoctuleBridge(context, event -> emitOnEvent(new JSONObject(event).toString()), context::getCurrentActivity);
  }

  @Override
  public void start(double id, @NonNull String method, @NonNull ReadableMap arguments) {
    bridge.start((int) id, method, arguments.toHashMap());
  }

  @Override
  public void cancel(double id) {
    bridge.cancel((int) id);
  }

  @Override
  public void invalidate() {
    bridge.close();
    super.invalidate();
  }
}
