package rs.rover.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int STREAM_PERMISSIONS = 1;
    private static final int TEXT = Color.rgb(237, 244, 250);
    private static final int MUTED = Color.rgb(165, 181, 201);
    private static final int ACCENT = Color.rgb(114, 229, 206);

    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences settings;
    private EditText address;
    private EditText key;
    private Button start;
    private Button stop;
    private Button battery;
    private TextView status;
    private boolean starting;
    private String inputError;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshStatus();
            main.postDelayed(this, 300);
        }
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = getSharedPreferences("rover", MODE_PRIVATE);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true);
        page.setPadding(dp(24), dp(24), dp(24), dp(24));
        scroll.addView(page);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                Insets safe = windowInsets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return windowInsets;
            });
        }

        TextView brand = text("Rover", 16, ACCENT);
        brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(page, brand, 0);
        TextView title = text("Kamera na roveru", 29, TEXT);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(page, title, 12);
        add(page, text("Kada prenos krene, zaključaj telefon. Kamera će nastaviti da šalje sliku.", 16, MUTED), 8);

        address = field(page, "Adresa servera", "http://192.168.1.10:8080",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 26);
        address.setText(settings.getString(CameraService.EXTRA_ADDRESS, ""));
        key = field(page, "Ključ za slanje", "Ključ iz konzole servera",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 16);
        key.setText(settings.getString(CameraService.EXTRA_KEY, ""));
        key.setSaveEnabled(false);

        start = button("Pokreni prenos", ACCENT, Color.rgb(11, 39, 39));
        add(page, start, 22);
        start.setOnClickListener(v -> requestStart());
        stop = button("Zaustavi prenos", Color.rgb(35, 51, 71), TEXT);
        add(page, stop, 8);
        stop.setOnClickListener(v -> stopService(new Intent(this, CameraService.class)));

        status = text("", 16, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, status, 18);
        battery = button("Dozvoli prenos dok telefon miruje", Color.rgb(35, 51, 71), TEXT);
        battery.setOnClickListener(v -> requestBatteryExemption());
        add(page, battery, 20);
        refreshStatus();
    }

    @Override public void onResume() {
        super.onResume();
        PowerManager power = getSystemService(PowerManager.class);
        battery.setVisibility(power.isIgnoringBatteryOptimizations(getPackageName()) ? View.GONE : View.VISIBLE);
        main.post(refresh);
    }

    @Override public void onPause() {
        main.removeCallbacks(refresh);
        super.onPause();
    }

    private void requestStart() {
        try {
            StreamConfig config = StreamConfig.parse(address.getText().toString(), key.getText().toString());
            settings.edit().putString(CameraService.EXTRA_ADDRESS, config.origin.toString())
                    .putString(CameraService.EXTRA_KEY, config.key).apply();
        } catch (IllegalArgumentException e) {
            inputError = e.getMessage();
            refreshStatus();
            return;
        }

        List<String> permissions = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= 33 && !settings.getBoolean("notification-asked", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            settings.edit().putBoolean("notification-asked", true).apply();
        }
        if (permissions.isEmpty()) startStream();
        else requestPermissions(permissions.toArray(new String[0]), STREAM_PERMISSIONS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != STREAM_PERMISSIONS || results.length == 0) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startStream();
        } else {
            inputError = "Dozvoli pristup kameri u podešavanjima aplikacije.";
            refreshStatus();
        }
    }

    private void startStream() {
        inputError = null;
        if (getCurrentFocus() != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            getCurrentFocus().clearFocus();
        }
        Intent intent = new Intent(this, CameraService.class)
                .putExtra(CameraService.EXTRA_ADDRESS, settings.getString(CameraService.EXTRA_ADDRESS, ""))
                .putExtra(CameraService.EXTRA_KEY, settings.getString(CameraService.EXTRA_KEY, ""));
        try {
            startForegroundService(intent);
            starting = true;
            main.postDelayed(() -> {
                starting = false;
                refreshStatus();
            }, 1500);
        } catch (RuntimeException e) {
            inputError = "Prenos nije mogao da krene. Pokušaj dok je aplikacija otvorena.";
        }
        refreshStatus();
    }

    private void refreshStatus() {
        boolean running = CameraService.running;
        boolean editable = !running && !starting;
        address.setEnabled(editable);
        key.setEnabled(editable);
        start.setEnabled(editable);
        start.setAlpha(editable ? 1f : .55f);
        stop.setVisibility(running ? View.VISIBLE : View.GONE);
        String message = inputError != null ? inputError : CameraService.status;
        if (starting && !running && CameraService.INACTIVE.equals(message)) message = "Pokretanje kamere…";
        if (!message.contentEquals(status.getText())) status.setText(message);
    }

    private void requestBatteryExemption() {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", getPackageName(), null));
        if (intent.resolveActivity(getPackageManager()) != null) {
            startActivity(intent);
        } else {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private EditText field(LinearLayout parent, String label, String example, int inputType, int margin) {
        EditText input = new EditText(this);
        input.setId(View.generateViewId());
        input.setSingleLine(true);
        input.setInputType(inputType);
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setHint(example);
        input.setTextSize(16);
        input.setMinHeight(dp(48));
        input.setPadding(dp(12), dp(9), dp(12), dp(9));
        input.setBackground(surface(Color.rgb(17, 26, 39), Color.rgb(58, 76, 99)));
        input.setOnFocusChangeListener((v, focused) -> v.setBackground(
                surface(Color.rgb(17, 26, 39), focused ? ACCENT : Color.rgb(58, 76, 99))));
        TextView caption = text(label, 15, TEXT);
        caption.setLabelFor(input.getId());
        add(parent, caption, margin);
        add(parent, input, 6);
        return input;
    }

    private Button button(String label, int background, int foreground) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(foreground);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setBackground(surface(background, background));
        return button;
    }

    private TextView text(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private GradientDrawable surface(int color, int outline) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setStroke(dp(1), outline);
        background.setCornerRadius(dp(9));
        return background;
    }

    private void add(LinearLayout parent, View child, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topMargin);
        parent.addView(child, params);
    }

    private int dp(int pixels) {
        return Math.round(pixels * getResources().getDisplayMetrics().density);
    }
}
