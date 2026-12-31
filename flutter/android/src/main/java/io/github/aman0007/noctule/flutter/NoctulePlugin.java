package io.github.aman0007.noctule.flutter;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import androidx.annotation.NonNull;
import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.PluginRegistry;
import io.github.aman0007.noctule.android.bridge.NoctuleBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Connects the Dart code to {@link NoctuleBridge}, and asks for the microphone. Flutter calls it on the main thread. */
public final class NoctulePlugin
    implements FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler, PluginRegistry.RequestPermissionsResultListener {
  private static final int MICROPHONE_REQUEST = 0x4e43;

  private final List<MethodChannel.Result> askedForMicrophone = new ArrayList<>();
  private Context context;
  private MethodChannel channel;
  private NoctuleBridge bridge;
  private ActivityPluginBinding activity;

  @Override
  public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
    context = binding.getApplicationContext();
    channel = new MethodChannel(binding.getBinaryMessenger(), "noctule");
    channel.setMethodCallHandler(this);
    MethodChannel events = channel;
    bridge = new NoctuleBridge(context, event -> events.invokeMethod("event", event), this::visibleActivity);
  }

  @Override
  public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
    channel.setMethodCallHandler(null);
    bridge.close();
  }

  @Override
  public void onMethodCall(@NonNull MethodCall call, @NonNull MethodChannel.Result result) {
    switch (call.method) {
      case "start" -> {
        int id = Objects.requireNonNull(call.<Integer>argument("id"));
        String method = Objects.requireNonNull(call.argument("method"));
        Map<String, Object> arguments = Objects.requireNonNull(call.argument("arguments"));
        bridge.start(id, method, arguments);
        result.success(null);
      }
      case "cancel" -> {
        bridge.cancel((Integer) call.arguments);
        result.success(null);
      }
      case "requestMicrophone" -> requestMicrophone(result);
      default -> result.notImplemented();
    }
  }

  private Activity visibleActivity() {
    return activity == null ? null : activity.getActivity();
  }

  private void requestMicrophone(MethodChannel.Result result) {
    if (hasMicrophone() || activity == null) {
      result.success(hasMicrophone());
      return;
    }
    askedForMicrophone.add(result);
    if (askedForMicrophone.size() == 1) {
      Activity screen = activity.getActivity();
      screen.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, MICROPHONE_REQUEST);
    }
  }

  @Override
  public boolean onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] results) {
    if (code != MICROPHONE_REQUEST) return false;
    answerMicrophoneRequests();
    return true;
  }

  private void answerMicrophoneRequests() {
    List<MethodChannel.Result> waiting = new ArrayList<>(askedForMicrophone);
    askedForMicrophone.clear();
    for (MethodChannel.Result result : waiting) result.success(hasMicrophone());
  }

  private boolean hasMicrophone() {
    return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
  }

  @Override
  public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
    activity = binding;
    binding.addRequestPermissionsResultListener(this);
  }

  @Override
  public void onDetachedFromActivity() {
    // The answer to an open question will not come any more.
    answerMicrophoneRequests();
    leaveActivity();
  }

  @Override
  public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
    onAttachedToActivity(binding);
  }

  @Override
  public void onDetachedFromActivityForConfigChanges() {
    leaveActivity();
  }

  private void leaveActivity() {
    if (activity != null) activity.removeRequestPermissionsResultListener(this);
    activity = null;
  }
}
