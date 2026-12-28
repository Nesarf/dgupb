package com.dsh.rec;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.animation.ValueAnimator;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.io.File;
import java.io.InputStream;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    static final int REQ_CAPTURE = 1001;
    static final int REQ_PERM = 1002;
    static final int REQ_PICK = 3001;
    static final int REQ_PICK_MULTI = 3002;
    TextView postTxt;

    static final int BG = 0xFF0B0B10;
    static final int CARD = 0xFF16161E;
    static final int TXT = 0xFFFFFFFF;
    static final int SUB = 0xFF83838F;
    static final int ACCENT = 0xFF5B8CFF;

    MediaProjectionManager mpm;
    TextView statusTxt, timerTxt, subTxt, rowRes, rowFps, rowBr, rowVc, rowAud, rowAf, rowCont, rowGain, rowNr;
    Button mainBtn, pauseBtn;
    ValueAnimator pulse;
    boolean paused;
    boolean recording;
    BroadcastReceiver rx;
    Handler h = new Handler(Looper.getMainLooper());
    SharedPreferences sp;
    float d;

    String[][] RES = {{"原始", "0"}, {"2160p", "2160"}, {"1440p", "1440"}, {"1080p", "1080"}, {"720p", "720"}};
    String[][] FPS = {{"24", "24"}, {"30", "30"}, {"60", "60"}, {"120", "120"}};
    String[][] BR = {{"4 Mbps", "4000000"}, {"8 Mbps", "8000000"}, {"16 Mbps", "16000000"}, {"24 Mbps", "24000000"}, {"32 Mbps", "32000000"}};
    String[][] VCODE = {{"H.264", "video/avc"}, {"H.265", "video/hevc"}, {"AV1", "video/av01"}, {"VP9", "video/x-vnd.on2.vp9"}};
    String[][] AUD = {{"系统内录", "0"}, {"麦克风", "1"}, {"内录+麦克风", "3"}, {"静音", "2"}};
    String[][] AFMT = {{"AAC", "0"}, {"PCM 无损", "1"}, {"Opus", "2"}, {"FLAC", "3"}};
    String[][] CONT = {{"MP4", "0"}, {"MKV", "1"}, {"WebM", "2"}};
    String[][] GAIN = {{"0 dB", "1.0"}, {"+6 dB", "2.0"}, {"+12 dB", "4.0"}, {"-6 dB", "0.5"}};
    String[][] NR = {{"关", "0"}, {"轻", "300"}, {"中", "800"}, {"强", "2000"}};
    int ri = 3, fi = 1, bi = 1, vi = 0, ai = 0, afi = 0, ci = 0, gi = 0, ni = 0;
    int pendingFx = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        sp = getSharedPreferences("cfg", MODE_PRIVATE);
        d = getResources().getDisplayMetrics().density;
        loadSettings();
        buildUi();
        if (!FfNative.ready() && FfNative.loadError() != null) {
            String err = FfNative.loadError();
            android.util.Log.e("DSHRec", "ffmpeg load failed: " + err);
            try {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "ff-error.txt");
                cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain");
                android.net.Uri u = getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u != null) {
                    java.io.OutputStream os = getContentResolver().openOutputStream(u);
                    if (os != null) {
                        os.write(err.getBytes("UTF-8"));
                        os.close();
                    }
                }
            } catch (Throwable ignored) {
            }
            postTxt.setText("ffmpeg 加载失败，详情见 Download/ff-error.txt");
        }
        if (android.os.Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {}
        }

        rx = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String s = i.getStringExtra("state");
                if ("tick".equals(s)) {
                    long ms = i.getLongExtra("ms", 0);
                    timerTxt.setText(fmt(ms));
                } else if ("paused".equals(s)) {
                    paused = true; pauseBtn.setText("继续");
                    statusTxt.setText("已暂停");
                } else if ("resumed".equals(s)) {
                    paused = false; pauseBtn.setText("暂停");
                    statusTxt.setText("录制中");
                } else if ("saved".equals(s)) {
                    recording = false; setBtn(false);
                    statusTxt.setText("已保存到相册");
                } else if ("error".equals(s)) {
                    recording = false; setBtn(false);
                    statusTxt.setText("出错: " + i.getStringExtra("msg"));
                }
            }
        };
        registerReceiver(rx, new IntentFilter("com.dsh.rec.STATE"), Context.RECEIVER_NOT_EXPORTED);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
        }
    }

    void loadSettings() {
        ri = indexOf(RES, sp.getString("res", "1080"));
        fi = indexOf(FPS, sp.getString("fps", "30"));
        bi = indexOf(BR, sp.getString("br", "8000000"));
        vi = indexOf(VCODE, sp.getString("vc", "video/avc"));
        ai = indexOf(AUD, sp.getString("aud", "0"));
        afi = indexOf(AFMT, sp.getString("af", "0"));
        ci = indexOf(CONT, sp.getString("cont", "0"));
        gi = indexOf(GAIN, sp.getString("gain", "1.0"));
        ni = indexOf(NR, sp.getString("nr", "0"));
    }

    static int indexOf(String[][] t, String v) {
        for (int i = 0; i < t.length; i++) if (t[i][1].equals(v)) return i;
        return 0;
    }

    void save() {
        sp.edit().putString("res", RES[ri][1]).putString("fps", FPS[fi][1])
                .putString("br", BR[bi][1]).putString("vc", VCODE[vi][1])
                .putString("aud", AUD[ai][1]).putString("af", AFMT[afi][1])
                .putString("cont", CONT[ci][1]).putString("gain", GAIN[gi][1]).putString("nr", NR[ni][1]).apply();
    }

    static String fmt(long ms) {
        long s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    TextView label(String t, int color, int sp) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextColor(color); v.setTextSize(sp);
        return v;
    }

    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD); g.setCornerRadius(20 * d);
        l.setBackground(g);
        int p = (int) (24 * d);
        l.setPadding(p, p, p, p);
        return l;
    }

    LinearLayout settingRow(String title, TextView value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (13 * d), 0, (int) (13 * d));
        TextView t = label(title, TXT, 15);
        t.setSingleLine(true);
        row.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        value.setTextSize(15);
        value.setTextColor(ACCENT);
        value.setGravity(Gravity.END);
        value.setSingleLine(true);
        row.addView(value, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    void buildUi() {
        boolean land = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int p = (int) (22 * d);
        outer.setPadding(p, (int) ((land ? 12 : 44) * d), p, p);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        buildControlColumn(left, land);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        buildConfigColumn(right);

        if (land) {
            outer.addView(left, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.40f));
            ScrollView rsv = new ScrollView(this);
            rsv.addView(right, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            outer.addView(rsv, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.60f));
        } else {
            outer.addView(left, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            outer.addView(right, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        sv.addView(outer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);
    }

    void buildControlColumn(LinearLayout col, boolean land) {
        ImageView icon = new ImageView(this);
        int isz = (int) ((land ? 72 : 104) * d);
        icon.setImageResource(R.mipmap.ic_launcher_foreground);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable circleBg = new GradientDrawable();
        circleBg.setShape(GradientDrawable.OVAL);
        circleBg.setColor(0xFFFFFFFF);
        icon.setBackground(circleBg);
        icon.setClipToOutline(true);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(isz, isz);
        ip.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(icon, ip);

        TextView title = label("リーリア", TXT, land ? 19 : 24);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = (int) ((land ? 4 : 10) * d);
        col.addView(title, tp);

        subTxt = label("H.264 · AAC 48kHz · " + ffTag(), SUB, 12);
        subTxt.setGravity(Gravity.CENTER);
        col.addView(subTxt);

        LinearLayout st = card();
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = (int) ((land ? 10 : 22) * d);
        col.addView(st, cp);

        statusTxt = label("准备就绪", SUB, 14);
        st.addView(statusTxt);
        timerTxt = label("00:00", TXT, land ? 26 : 34);
        timerTxt.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        st.addView(timerTxt);

        mainBtn = new Button(this);
        setBtn(false);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) ((land ? 52 : 62) * d));
        bp.topMargin = (int) ((land ? 10 : 18) * d);
        col.addView(mainBtn, bp);
        mainBtn.setOnClickListener(v -> { if (recording) stopFlow(); else startFlow(); });

        pauseBtn = new Button(this);
        pauseBtn.setText("暂停");
        pauseBtn.setTextSize(15);
        pauseBtn.setTextColor(Color.parseColor("#C8C8D4"));
        pauseBtn.setAllCaps(false);
        GradientDrawable pg = new GradientDrawable();
        pg.setColor(0xFF1E1E28);
        pg.setCornerRadius(24 * d);
        pauseBtn.setBackground(pg);
        pauseBtn.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (46 * d));
        pp.topMargin = (int) (8 * d);
        col.addView(pauseBtn, pp);
        pauseBtn.setOnClickListener(v -> {
            Intent pi = new Intent(this, ScreenRecordService.class);
            pi.setAction(paused ? "RESUME" : "PAUSE");
            startService(pi);
        });
    }

    void buildConfigColumn(LinearLayout col) {
        LinearLayout cfg = card();
        col.addView(cfg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rowRes = label("", ACCENT, 15);
        rowFps = label("", ACCENT, 15);
        rowBr = label("", ACCENT, 15);
        rowVc = label("", ACCENT, 15);
        rowAud = label("", ACCENT, 15);
        rowAf = label("", ACCENT, 15);
        cfg.addView(settingRow("分辨率", rowRes));
        cfg.addView(settingRow("帧率", rowFps));
        cfg.addView(settingRow("码率", rowBr));
        cfg.addView(settingRow("视频编码", rowVc));
        cfg.addView(settingRow("音频源", rowAud));
        cfg.addView(settingRow("音频格式", rowAf));
        rowCont = label("", ACCENT, 15);
        cfg.addView(settingRow("容器格式", rowCont));
        rowGain = label("", ACCENT, 15);
        cfg.addView(settingRow("音频增益", rowGain));
        rowNr = label("", ACCENT, 15);
        cfg.addView(settingRow("降噪门限", rowNr));
        refresh();

        rowRes.setOnClickListener(v -> { ri = (ri + 1) % RES.length; refresh(); save(); });
        rowFps.setOnClickListener(v -> { fi = (fi + 1) % FPS.length; refresh(); save(); });
        rowBr.setOnClickListener(v -> { bi = (bi + 1) % BR.length; refresh(); save(); });
        rowVc.setOnClickListener(v -> { vi = (vi + 1) % VCODE.length; refresh(); save(); });
        rowAud.setOnClickListener(v -> { ai = (ai + 1) % AUD.length; refresh(); save(); });
        rowAf.setOnClickListener(v -> { afi = (afi + 1) % AFMT.length; refresh(); save(); });
        rowCont.setOnClickListener(v -> { ci = (ci + 1) % CONT.length; refresh(); save(); });
        rowGain.setOnClickListener(v -> { gi = (gi + 1) % GAIN.length; refresh(); save(); });
        rowNr.setOnClickListener(v -> { ni = (ni + 1) % NR.length; refresh(); save(); });

        LinearLayout postCard = card();
        LinearLayout.LayoutParams pc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pc.topMargin = (int) (14 * d);
        col.addView(postCard, pc);
        postTxt = label("后期处理", TXT, 15);
        postCard.addView(postTxt);

        Button btnTrim = new Button(this);
        btnTrim.setText("无损裁剪");
        btnTrim.setAllCaps(false);
        btnTrim.setTextSize(15);
        btnTrim.setTextColor(Color.WHITE);
        GradientDrawable tg = new GradientDrawable();
        tg.setColor(0xFF23232E);
        tg.setCornerRadius(20 * d);
        btnTrim.setBackground(tg);
        LinearLayout.LayoutParams tp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (48 * d));
        tp2.topMargin = (int) (10 * d);
        postCard.addView(btnTrim, tp2);
        btnTrim.setOnClickListener(v -> pickFile(false));

        Button btnCat = new Button(this);
        btnCat.setText("拼接多段");
        btnCat.setAllCaps(false);
        btnCat.setTextSize(15);
        btnCat.setTextColor(Color.WHITE);
        GradientDrawable cg = new GradientDrawable();
        cg.setColor(0xFF23232E);
        cg.setCornerRadius(20 * d);
        btnCat.setBackground(cg);
        LinearLayout.LayoutParams cp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (48 * d));
        cp3.topMargin = (int) (8 * d);
        postCard.addView(btnCat, cp3);
        btnCat.setOnClickListener(v -> pickMulti());

        Button btnFx = new Button(this);
        btnFx.setText("效果处理");
        btnFx.setAllCaps(false);
        btnFx.setTextSize(15);
        btnFx.setTextColor(Color.WHITE);
        GradientDrawable fg = new GradientDrawable();
        fg.setColor(0xFF23232E);
        fg.setCornerRadius(d * 14);
        btnFx.setBackground(fg);
        btnFx.setOnClickListener(v -> showFxMenu());
        postCard.addView(btnFx, tp2);

        TextView tip = label("录好的文件会存入相册 · Movies/DSH录屏", SUB, 12);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tpp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tpp.topMargin = (int) (14 * d);
        col.addView(tip, tpp);
    }


    void refresh() {
        rowRes.setText(RES[ri][0]);
        rowFps.setText(FPS[fi][0] + " fps");
        rowBr.setText(BR[bi][0]);
        rowVc.setText(VCODE[vi][0]);
        rowAud.setText(AUD[ai][0]);
        rowAf.setText(AFMT[afi][0]);
        rowCont.setText(CONT[ci][0]);
        rowGain.setText(GAIN[gi][0]);
        rowNr.setText(NR[ni][0]);
        if (subTxt != null) {
            subTxt.setText(VCODE[vi][0] + " · " + AFMT[afi][0] + " · " + ffTag());
        }
    }

    void setBtn(boolean rec) {
        recording = rec;
        if (mainBtn == null) return;
        mainBtn.setText(rec ? "停止并保存" : "开始录制");
        mainBtn.setTextSize(17);
        mainBtn.setTextColor(Color.WHITE);
        GradientDrawable g = new GradientDrawable(
                rec ? GradientDrawable.Orientation.LEFT_RIGHT : GradientDrawable.Orientation.LEFT_RIGHT,
                rec ? new int[]{0xFFFF4D6A, 0xFFFF7A45} : new int[]{0xFF5B8CFF, 0xFF9B5BFF});
        g.setCornerRadius(31 * d);
        mainBtn.setBackground(g);
        mainBtn.setAllCaps(false);
        if (pauseBtn != null) {
            pauseBtn.setVisibility(rec ? android.view.View.VISIBLE : android.view.View.GONE);
            pauseBtn.setText("暂停");
        }
        paused = false;
        if (!rec) timerTxt.setText("00:00");
        if (rec) startPulse(); else stopPulse();
    }

    void startPulse() {
        stopPulse();
        pulse = ValueAnimator.ofFloat(1f, 0.7f);
        pulse.setDuration(900);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(a -> mainBtn.setAlpha((float) a.getAnimatedValue()));
        pulse.start();
    }

    void stopPulse() {
        if (pulse != null) { pulse.cancel(); pulse = null; }
        if (mainBtn != null) mainBtn.setAlpha(1f);
    }

    void pickFile(boolean multi) {
        postTxt.setText("请选择视频文件");
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("video/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (multi) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, multi ? REQ_PICK_MULTI : REQ_PICK);
    }

    void pickMulti() { pickFile(true); }

    File copyUri(Uri uri) throws Exception {
        File tmp = new File(getCacheDir(), "pick-" + System.currentTimeMillis() + ".mp4");
        InputStream in = getContentResolver().openInputStream(uri);
        java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        in.close(); out.close();
        return tmp;
    }

    void askTrim(File src) {
        android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("起始秒-结束秒");
        et.setText("0-5");
        et.setSelectAllOnFocus(true);
        new android.app.AlertDialog.Builder(this)
                .setTitle("裁剪范围")
                .setView(et)
                .setPositiveButton("开始", (dd, w) -> {
                    try {
                        String[] p = et.getText().toString().trim().split("-");
                        long s0 = (long) (Double.parseDouble(p[0].trim()) * 1000000);
                        long s1 = (long) (Double.parseDouble(p[1].trim()) * 1000000);
                        postTxt.setText("裁剪中…");
                        new Thread(() -> {
                            try {
                                File out = new File(getCacheDir(), "trim-" + System.currentTimeMillis() + ".mp4");
                                MediaClipper.trim(src, out, s0, s1);
                                publishFile(out);
                                runOnUiThread(() -> postTxt.setText("裁剪完成，已存入相册"));
                            } catch (Exception e) {
                                runOnUiThread(() -> postTxt.setText("裁剪失败: " + e));
                            }
                        }).start();
                    } catch (Exception e) {
                        postTxt.setText("格式错误，用 3-12 这种写法");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void publishFile(File f) {
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, f.getName());
            v.put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            v.put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, "Movies/DSH录屏");
            Uri uri = getContentResolver().insert(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            InputStream in = new java.io.FileInputStream(f);
            java.io.OutputStream out = getContentResolver().openOutputStream(uri);
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            in.close(); out.close();
            f.delete();
        } catch (Exception ignored) {}
    }

    void startFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERM);
            return;
        }
        if (ScreenRecordService.cachedValid) {
            Intent i = new Intent(this, ScreenRecordService.class);
            i.setAction("START_REUSE");
            startForegroundService(i);
            setBtn(true);
            statusTxt.setText("录制中");
            return;
        }
        Intent cap;
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            cap = mpm.createScreenCaptureIntent(
                    android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            cap = mpm.createScreenCaptureIntent();
        }
        startActivityForResult(cap, REQ_CAPTURE);
    }

    void stopFlow() {
        Intent i = new Intent(this, ScreenRecordService.class);
        i.setAction("STOP");
        startService(i);
        statusTxt.setText("正在保存…");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                try {
                    File picked = copyUri(data.getData());
                    if (pendingFx >= 0) { runFx(pendingFx, picked); pendingFx = -1; }
                    else askTrim(picked);
                } catch (Exception e) { postTxt.setText("读取失败"); }
            }
            return;
        }
        if (req == REQ_PICK_MULTI) {
            if (res == RESULT_OK && data != null) {
                java.util.List<Uri> uris = new java.util.ArrayList<>();
                if (data.getClipData() != null) {
                    for (int k = 0; k < data.getClipData().getItemCount(); k++)
                        uris.add(data.getClipData().getItemAt(k).getUri());
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                if (uris.isEmpty()) return;
                postTxt.setText("拼接中…");
                new Thread(() -> {
                    try {
                        java.util.List<File> files = new java.util.ArrayList<>();
                        for (Uri u : uris) files.add(copyUri(u));
                        File out = new File(getCacheDir(), "cat-" + System.currentTimeMillis() + ".mp4");
                        MediaClipper.concat(files, out);
                        publishFile(out);
                        runOnUiThread(() -> postTxt.setText("拼接完成，已存入相册"));
                    } catch (Exception e) {
                        runOnUiThread(() -> postTxt.setText("拼接失败: " + e));
                    }
                }).start();
            }
            return;
        }
        if (req == REQ_CAPTURE) {
            if (res == RESULT_OK && data != null) {
                Intent i = new Intent(this, ScreenRecordService.class);
                i.setAction("START");
                i.putExtra("code", res);
                i.putExtra("data", data);
                startForegroundService(i);
                setBtn(true);
                statusTxt.setText("录制中");
            } else {
                statusTxt.setText("已取消");
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(rx); } catch (Exception ignored) {}
    }


    String ffTag() {
        if (FfNative.ready()) return "ffx264";
        String e = FfNative.loadError();
        if (e == null) e = "?";
        if (e.length() > 44) e = e.substring(0, 44);
        return "ff!" + e;
    }

    void showFxMenu() {
        final String[] items = {"淡入淡出 1 秒", "变速 2 倍", "变速 0.5 倍",
                "音量 +6 dB", "音量 -6 dB", "转封装（只换容器）"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("效果处理")
                .setItems(items, (d2, which) -> { pendingFx = which; pickFile(false); })
                .setNegativeButton("取消", null)
                .show();
    }

    void runFx(int which, File in) {
        File dir = new File("/sdcard/Movies/DSH录屏");
        dir.mkdirs();
        final File out = new File(dir, "fx-" + System.currentTimeMillis() + ".mp4");
        postTxt.setText("处理中…");
        FfProcessor.Callback cb = (ok, msg, f) -> runOnUiThread(() -> {
            if (ok) postTxt.setText("已生成 " + out.getName());
            else postTxt.setText("失败：" + (msg == null ? "未知" : msg));
        });
        switch (which) {
            case 0: {
                double dur = 0;
                try {
                    android.media.MediaMetadataRetriever mm = new android.media.MediaMetadataRetriever();
                    mm.setDataSource(in.getAbsolutePath());
                    dur = Long.parseLong(mm.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)) / 1000.0;
                    mm.release();
                } catch (Throwable ignored) {}
                FfProcessor.fade(in, out, dur > 0 ? dur : 10, 1.0, cb);
                break;
            }
            case 1: FfProcessor.speed(in, out, 2.0, cb); break;
            case 2: FfProcessor.speed(in, out, 0.5, cb); break;
            case 3: FfProcessor.volume(in, out, 6.0, cb); break;
            case 4: FfProcessor.volume(in, out, -6.0, cb); break;
            default: FfProcessor.remux(in, out, cb); break;
        }
    }
}
