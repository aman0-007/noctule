package io.github.aman0007.noctule.reactnative;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.facebook.react.BaseReactPackage;
import com.facebook.react.bridge.NativeModule;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.module.model.ReactModuleInfo;
import com.facebook.react.module.model.ReactModuleInfoProvider;
import java.util.Map;

/** Found by React Native's autolinking. */
public final class NoctulePackage extends BaseReactPackage {
  @Nullable
  @Override
  public NativeModule getModule(@NonNull String name, @NonNull ReactApplicationContext context) {
    return name.equals(NoctuleModule.NAME) ? new NoctuleModule(context) : null;
  }

  @NonNull
  @Override
  public ReactModuleInfoProvider getReactModuleInfoProvider() {
    ReactModuleInfo info =
        new ReactModuleInfo(NoctuleModule.NAME, NoctuleModule.class.getName(), false, false, false, true);
    return () -> Map.of(NoctuleModule.NAME, info);
  }
}
