package com.hkg.carrotbridge.panel;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Right-hand split-screen AppWidget for Open-HMG/HMG-API (slot 22).
 * Concept E Bento layout: live driving/event hero (blue idle sign, red active sign,
 * 3-type speed camera symbols, Korean yellow bump triangle, section control gate)
 * paired with compact Comma / Wireless / Vehicle GPS status tiles.
 */
public class CarrotPanelWidget extends AppWidgetProvider {

    public static final String ACTION_UPDATE = "com.hkg.carrotbridge.panel.ACTION_UPDATE";
    public static final String ACTION_OPEN_DASHBOARD = "com.hkg.carrotbridge.panel.ACTION_OPEN_DASHBOARD";

    static final String STATUS_PATH_PRIMARY = "/dev/hkg_tmp/carrotbridge_status.json";
    static final String STATUS_PATH_FALLBACK = "/data/local/tmp/carrotbridge_status.json";
    static final String SHOW_UI_TRIGGER_PATH = "/dev/hkg_tmp/carrotbridge_show_ui";
    private static final long STALE_TIMEOUT_MS = 30000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    static final int TONE_OK = 0;
    static final int TONE_INFO = 1;
    static final int TONE_WARN = 2;
    static final int TONE_OFF = 3;

    // Concept E Warm Charcoal + Genesis Copper-Gold palette (matches CarrotBridgeMain)
    private static final int C_TEXT = 0xFFF2EFE9;
    private static final int C_MUTED = 0xFF9B968D;
    private static final int C_FAINT = 0xFF75716A;
    private static final int C_TRACK = 0xFF2A2D33;
    private static final int C_ACCENT = 0xFFE29E4F;
    private static final int C_OK = 0xFF7AD1A5;
    private static final int C_INFO = 0xFF62B5F6;
    private static final int C_WARN = 0xFFF59E0B;
    private static final int C_SIGN_RED = 0xFFC93A3A;
    private static final int C_SIGN_BLUE = 0xFF2B7DE9;
    private static final int C_WHITE = 0xFFF6F4EF;

    private static int toneColor(int tone) {
        if (tone == TONE_OK) return C_OK;
        if (tone == TONE_INFO) return C_INFO;
        if (tone == TONE_WARN) return C_WARN;
        return C_FAINT;
    }

    public static final class PanelState {
        public String bridgeVersion = "";
        public int commaTone = TONE_WARN;
        public String commaValue = "대기 중";
        public String commaSub = "브릿지 서비스 연결 대기 중";
        public int gpsTone = TONE_WARN;
        public String gpsValue = "대기 중";
        public String gpsSub = "위성 신호를 기다리는 중";
        public int gpsMeterPct = 0;
        public int radioTone = TONE_OFF;
        public String radioIcon = "hotspot";
        public String radioValue = "확인 중";
        public String radioSub = "-";
        public String wlanIface = "";
        // Live driving / enforcement telemetry from status JSON lastPacket
        public int nRoadLimitSpeed = 0;
        public int roadcate = 4;
        public double nPosSpeed = 0.0;
        public int nSdiType = -1;
        public int nSdiSpeedLimit = 0;
        public int nSdiDist = -1;
        public int nSdiBlockType = -1;
        public int nSdiBlockSpeed = 0;
        public int nSdiBlockDist = 0;
        public int nSdiBlockAverageSpeed = 0;
        public int nSdiPlusType = -1;
        public int nSdiPlusSpeedLimit = 0;
        public int nSdiPlusDist = 0;
        public boolean sectionAvgControlEnabled = false;
        public int bumpFallbackStartDistM = 40;
        public int commaSafetyFactorPct = 100;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (ACTION_UPDATE.equals(action)) {
            PanelState diskState = readStatusFromDisk(System.currentTimeMillis());
            PanelState fromIntent = fromUpdateIntent(intent, diskState);
            renderAll(context, fromIntent != null ? fromIntent : diskState);
        } else if (ACTION_OPEN_DASHBOARD.equals(action)) {
            triggerDashboardOverlay();
            renderAll(context, readStatusFromDisk(System.currentTimeMillis()));
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (context == null || appWidgetManager == null || appWidgetIds == null || appWidgetIds.length == 0) {
            return;
        }
        RemoteViews views = buildRemoteViews(context, readStatusFromDisk(System.currentTimeMillis()));
        appWidgetManager.updateAppWidget(appWidgetIds, views);
    }

    private static void renderAll(Context context, PanelState state) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            if (mgr == null) return;
            ComponentName cn = new ComponentName(context, CarrotPanelWidget.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids != null && ids.length > 0) {
                mgr.updateAppWidget(ids, buildRemoteViews(context, state));
            } else {
                mgr.updateAppWidget(cn, buildRemoteViews(context, state));
            }
        } catch (Throwable ignored) {
        }
    }

    private static String resolveEventKind(PanelState s) {
        if (s.nSdiBlockType > 0 || s.nSdiType == 3 || s.nSdiType == 4) return "section";
        int t = s.nSdiType >= 0 ? s.nSdiType : s.nSdiPlusType;
        if (t == 1 || t == 75) return "fixed";
        if (t == 7 || t == 8) return "mobile";
        if (t == 0 || t == 2 || t == 76) return "signal";
        if (t == 22) return "bump";
        if (t == 20) return "school";
        if (t >= 0) return "fixed";
        return "idle";
    }

    private static String describeCamTitle(int type, int limit) {
        String base;
        if (type == 0) base = "신호 · 과속";
        else if (type == 76) base = "후면 신호·과속";
        else if (type == 1) base = "고정식 과속";
        else if (type == 75) base = "후면 고정식";
        else if (type == 7) base = "이동식 · 박스";
        else if (type == 22) base = "과속방지턱";
        else if (type == 20) base = "어린이보호구역";
        else base = "단속 카메라";
        return limit > 0 ? (base + " · " + limit) : base;
    }

    private static RemoteViews buildRemoteViews(Context context, PanelState s) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.carrot_panel_widget);

        rv.setImageViewBitmap(R.id.brand_dot, renderDotBitmap(C_ACCENT, 24));
        String hint = (s.bridgeVersion != null && !s.bridgeVersion.isEmpty())
                ? ("v" + s.bridgeVersion + " · 탭하여 대시보드 ›")
                : "탭하여 대시보드 ›";
        rv.setTextViewText(R.id.panel_hint, hint);

        // ---- 1. Hero driving / event card ----
        String evKind = resolveEventKind(s);
        boolean active = !"idle".equals(evKind);
        boolean hasSecBump = active && !"bump".equals(evKind) && s.nSdiPlusType == 22;
        boolean hasSecSchool = !hasSecBump && active && !"school".equals(evKind) && s.nSdiPlusType == 20;
        boolean showSec = hasSecBump || hasSecSchool;

        int heroRes = R.drawable.bg_hero_idle;
        int pillColor = 0xFF7DD3FC;
        int meterColor = C_WARN;
        int meterTrack = C_TRACK;
        String pillText = "감시 중";
        if ("fixed".equals(evKind)) {
            heroRes = R.drawable.bg_hero_fixed; pillColor = 0xFFFCA5A5; meterColor = 0xFFEF4444; meterTrack = 0xFF3A2222;
            pillText = s.nSdiType == 75 ? "후면 고정식" : "고정식";
        } else if ("mobile".equals(evKind)) {
            heroRes = R.drawable.bg_hero_mobile; pillColor = 0xFFFDBA74; meterColor = 0xFFF97316; meterTrack = 0xFF3B2B1E;
            pillText = "이동식";
        } else if ("signal".equals(evKind)) {
            heroRes = R.drawable.bg_hero_signal; pillColor = 0xFFFDE68A; meterColor = 0xFFF59E0B; meterTrack = 0xFF3A2E1B;
            pillText = s.nSdiType == 76 ? "후면 신호" : "신호·과속";
        } else if ("bump".equals(evKind) || "school".equals(evKind)) {
            heroRes = R.drawable.bg_hero_bump; pillColor = 0xFFFACC15; meterColor = 0xFFFACC15; meterTrack = 0xFF3B311B;
            pillText = "bump".equals(evKind) ? "방지턱 주의" : "보호구역";
        } else if ("section".equals(evKind)) {
            heroRes = R.drawable.bg_hero_section; pillColor = 0xFF34D399; meterColor = 0xFF34D399; meterTrack = 0xFF24352F;
            pillText = "구간단속";
        }
        if (showSec) {
            pillText = "동시 감지";
            pillColor = 0xFFF87171;
        }
        rv.setInt(R.id.w_hero_card, "setBackgroundResource", heroRes);
        rv.setImageViewBitmap(R.id.w_speed_sign, renderSpeedSignBitmap(s.nRoadLimitSpeed, active, 128));
        rv.setTextViewText(R.id.w_road_label, s.roadcate == 1 ? "고속도로" : "일반도로");
        rv.setTextViewText(R.id.w_speed_val, String.valueOf(Math.round(s.nPosSpeed)));
        rv.setTextViewText(R.id.w_pill, pillText);
        rv.setTextColor(R.id.w_pill, pillColor);

        rv.setImageViewBitmap(R.id.w_event_sign, renderEventSignBitmap(evKind, 148));
        if (!active) {
            rv.setTextViewText(R.id.w_event_title, "카메라 · 방지턱 없음");
            rv.setTextColor(R.id.w_event_title, 0xFFE2E8F0);
            rv.setTextViewText(R.id.w_event_main, "감시 중");
            rv.setTextColor(R.id.w_event_main, C_INFO);
            rv.setTextViewText(R.id.w_event_unit, "");
            rv.setTextViewText(R.id.w_event_sub, "감지 시 표지판과 빨간 원으로 전환");
            rv.setViewVisibility(R.id.w_event_meter, View.GONE);
        } else if ("section".equals(evKind)) {
            int eff = s.nSdiBlockSpeed > 0 ? Math.round(s.nSdiBlockSpeed * (s.commaSafetyFactorPct / 100f)) : 0;
            String title = s.nSdiBlockSpeed > 0
                    ? ("구간단속 " + s.nSdiBlockSpeed + (eff != s.nSdiBlockSpeed ? " (적용 " + eff + ")" : ""))
                    : "구간단속 중";
            rv.setTextViewText(R.id.w_event_title, title);
            rv.setTextColor(R.id.w_event_title, 0xFFA7F3D0);
            if (s.nSdiBlockDist >= 1000) {
                rv.setTextViewText(R.id.w_event_main, String.format(Locale.US, "%.1f", s.nSdiBlockDist / 1000.0));
                rv.setTextViewText(R.id.w_event_unit, "km 남음");
            } else {
                rv.setTextViewText(R.id.w_event_main, s.nSdiBlockDist > 0 ? String.valueOf(s.nSdiBlockDist) : "-");
                rv.setTextViewText(R.id.w_event_unit, s.nSdiBlockDist > 0 ? "m 남음" : "");
            }
            rv.setTextColor(R.id.w_event_main, C_WHITE);
            String avgTxt = s.nSdiBlockAverageSpeed > 0
                    ? ("구간 평균 " + s.nSdiBlockAverageSpeed + " km/h")
                    : "평균 속도 계산 중";
            rv.setTextViewText(R.id.w_event_sub, avgTxt);
            int pct = (s.nSdiBlockAverageSpeed > 0 && eff > 0)
                    ? clampPct(s.nSdiBlockAverageSpeed * 100 / Math.max(1, eff))
                    : 0;
            rv.setViewVisibility(R.id.w_event_meter, View.VISIBLE);
            rv.setImageViewBitmap(R.id.w_event_meter, renderMeterBitmap(pct, meterColor, meterTrack, 320, 14));
        } else {
            int camType = s.nSdiType >= 0 ? s.nSdiType : s.nSdiPlusType;
            int camLimit = s.nSdiType >= 0 ? s.nSdiSpeedLimit : s.nSdiPlusSpeedLimit;
            int camDist = s.nSdiType >= 0 ? s.nSdiDist : s.nSdiPlusDist;
            boolean isBump = "bump".equals(evKind);
            rv.setTextViewText(R.id.w_event_title, describeCamTitle(camType, camLimit));
            rv.setTextColor(R.id.w_event_title, isBump ? 0xFFFEF08A : 0xFFFDE68A);
            rv.setTextViewText(R.id.w_event_main, camDist >= 0 ? String.valueOf(camDist) : "-");
            rv.setTextColor(R.id.w_event_main, C_WHITE);
            rv.setTextViewText(R.id.w_event_unit, isBump ? "m → 6m" : "m 앞");
            String sub;
            if (isBump) {
                sub = "추정 거리 (설정 " + s.bumpFallbackStartDistM + "m 시작)";
            } else if (camLimit > 0 && s.nPosSpeed > camLimit + 0.5) {
                sub = "초과 +" + Math.round(s.nPosSpeed - camLimit) + " km/h";
            } else {
                sub = "실측 거리";
            }
            rv.setTextViewText(R.id.w_event_sub, sub);
            int maxRef = isBump ? Math.max(40, s.bumpFallbackStartDistM) : 500;
            int pct = camDist > 0 ? clampPct(100 - (camDist * 100 / maxRef)) : 100;
            rv.setViewVisibility(R.id.w_event_meter, View.VISIBLE);
            rv.setImageViewBitmap(R.id.w_event_meter, renderMeterBitmap(Math.max(8, pct), meterColor, meterTrack, 320, 14));
        }

        if (showSec) {
            rv.setViewVisibility(R.id.w_sec_strip, View.VISIBLE);
            rv.setImageViewBitmap(R.id.w_sec_icon, renderEventSignBitmap(hasSecBump ? "bump" : "school", 64));
            rv.setTextViewText(R.id.w_sec_text, hasSecBump ? "과속방지턱 (추정)" : "어린이보호구역");
            rv.setTextViewText(R.id.w_sec_dist, s.nSdiPlusDist > 0
                    ? (hasSecBump ? (s.nSdiPlusDist + "m → 6m") : (s.nSdiPlusDist + "m"))
                    : "-");
        } else {
            rv.setViewVisibility(R.id.w_sec_strip, View.GONE);
        }

        // ---- 2. Middle 2-column Bento status tiles ----
        int commaColor = toneColor(s.commaTone);
        rv.setImageViewBitmap(R.id.comma_icon, renderIconBitmap("comma", commaColor, 36));
        rv.setTextViewText(R.id.comma_value, s.commaValue);
        rv.setTextColor(R.id.comma_value, commaColor);
        rv.setTextViewText(R.id.comma_sub, s.commaSub);

        int radioColor = toneColor(s.radioTone);
        boolean radioOn = s.radioTone != TONE_OFF;
        rv.setTextViewText(R.id.radio_label, (s.wlanIface != null && !s.wlanIface.isEmpty()) ? ("무선 · " + s.wlanIface) : "무선");
        rv.setImageViewBitmap(R.id.radio_icon, renderIconBitmap(s.radioIcon, radioColor, 36));
        rv.setTextViewText(R.id.radio_value, s.radioValue);
        rv.setTextColor(R.id.radio_value, radioOn ? C_TEXT : C_FAINT);
        rv.setTextViewText(R.id.radio_sub, s.radioSub);

        // ---- 3. Bottom GPS + config summary ----
        int gpsColor = toneColor(s.gpsTone);
        rv.setImageViewBitmap(R.id.gps_icon, renderIconBitmap("satellite", gpsColor, 36));
        rv.setTextViewText(R.id.gps_value, s.gpsValue);
        rv.setTextColor(R.id.gps_value, gpsColor);
        rv.setTextViewText(R.id.gps_sub, s.gpsSub);
        rv.setImageViewBitmap(R.id.gps_meter, renderMeterBitmap(s.gpsMeterPct, gpsColor, C_TRACK, 380, 12));
        rv.setTextViewText(R.id.w_cfg_summary,
                "탄력제어 " + (s.sectionAvgControlEnabled ? "ON" : "OFF")
                        + " · 적용율 " + s.commaSafetyFactorPct + "%"
                        + " · 방지턱 " + s.bumpFallbackStartDistM + "m");

        Intent openIntent = new Intent(ACTION_OPEN_DASHBOARD);
        openIntent.setComponent(new ComponentName(context, CarrotPanelWidget.class));
        PendingIntent pi = PendingIntent.getBroadcast(
                context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT);
        rv.setOnClickPendingIntent(R.id.panel_card, pi);
        return rv;
    }

    private static PanelState fromUpdateIntent(Intent i, PanelState base) {
        if (!i.hasExtra("commaValue")) return null;
        PanelState s = base != null ? base : new PanelState();
        s.bridgeVersion = nonNull(i.getStringExtra("bridgeVersion"), s.bridgeVersion);
        s.commaTone = i.getIntExtra("commaTone", s.commaTone);
        s.commaValue = nonNull(i.getStringExtra("commaValue"), s.commaValue);
        s.commaSub = nonNull(i.getStringExtra("commaSub"), s.commaSub);
        s.gpsTone = i.getIntExtra("gpsTone", s.gpsTone);
        s.gpsValue = nonNull(i.getStringExtra("gpsValue"), s.gpsValue);
        s.gpsSub = nonNull(i.getStringExtra("gpsSub"), s.gpsSub);
        s.gpsMeterPct = clampPct(i.getIntExtra("gpsMeterPct", s.gpsMeterPct));
        s.radioTone = i.getIntExtra("radioTone", s.radioTone);
        s.radioIcon = nonNull(i.getStringExtra("radioIcon"), s.radioIcon);
        s.radioValue = nonNull(i.getStringExtra("radioValue"), s.radioValue);
        s.radioSub = nonNull(i.getStringExtra("radioSub"), s.radioSub);
        return s;
    }

    private static PanelState readStatusFromDisk(long nowMs) {
        try {
            File f = new File(STATUS_PATH_PRIMARY);
            if (!f.isFile()) {
                f = new File(STATUS_PATH_FALLBACK);
            }
            if (!f.isFile() || !f.canRead()) {
                return offlineState("CarrotNavi 서비스 연결 대기 중");
            }
            String text = readFileUtf8(f, 65536);
            if (text == null || text.trim().isEmpty()) {
                return offlineState("상태 파일 읽는 중");
            }
            return parseStatusJson(text, nowMs);
        } catch (Throwable t) {
            return offlineState("상태 읽기 실패");
        }
    }

    public static PanelState parseStatusJson(String json, long nowMs) {
        try {
            JSONObject obj = new JSONObject(json);
            long ts = obj.optLong("timestampMs", 0L);
            if (ts > 0L && nowMs > ts && (nowMs - ts) > STALE_TIMEOUT_MS) {
                PanelState stale = offlineState("브릿지 응답 대기 (" + ((nowMs - ts) / 1000L) + "초 전)");
                stale.bridgeVersion = obj.optString("bridgeVersion", "");
                return stale;
            }
            PanelState s = new PanelState();
            s.bridgeVersion = obj.optString("bridgeVersion", "");
            s.wlanIface = obj.optString("wlanIface", "");
            s.sectionAvgControlEnabled = obj.optBoolean("sectionAvgControlEnabled", false);
            s.bumpFallbackStartDistM = obj.optInt("bumpFallbackStartDistM", 40);
            s.commaSafetyFactorPct = obj.optInt("commaSafetyFactorPct", 100);

            JSONObject pkt = obj.optJSONObject("lastPacket");
            if (pkt != null) {
                s.nRoadLimitSpeed = pkt.optInt("nRoadLimitSpeed", 0);
                s.roadcate = pkt.optInt("roadcate", 4);
                s.nPosSpeed = pkt.optDouble("nPosSpeed", 0.0);
                s.nSdiType = pkt.optInt("nSdiType", -1);
                s.nSdiSpeedLimit = pkt.optInt("nSdiSpeedLimit", 0);
                s.nSdiDist = pkt.optInt("nSdiDist", -1);
                s.nSdiBlockType = pkt.optInt("nSdiBlockType", -1);
                s.nSdiBlockSpeed = pkt.optInt("nSdiBlockSpeed", 0);
                s.nSdiBlockDist = pkt.optInt("nSdiBlockDist", 0);
                s.nSdiBlockAverageSpeed = pkt.optInt("nSdiBlockAverageSpeed", 0);
                s.nSdiPlusType = pkt.optInt("nSdiPlusType", -1);
                s.nSdiPlusSpeedLimit = pkt.optInt("nSdiPlusSpeedLimit", 0);
                s.nSdiPlusDist = pkt.optInt("nSdiPlusDist", 0);
            }

            if (obj.has("commaValue") && obj.has("gpsTileValue")) {
                s.commaTone = obj.optInt("commaTone", TONE_WARN);
                s.commaValue = obj.optString("commaValue", "대기 중");
                s.commaSub = obj.optString("commaSub", "");
                s.gpsTone = obj.optInt("gpsTone", TONE_WARN);
                s.gpsValue = obj.optString("gpsTileValue", "대기 중");
                s.gpsSub = obj.optString("gpsTileSub", "");
                s.gpsMeterPct = clampPct(obj.optInt("gpsMeterPct", 0));
                s.radioTone = obj.optInt("radioTone", TONE_OFF);
                s.radioIcon = obj.optString("radioIcon", "hotspot");
                s.radioValue = obj.optString("radioValue", "확인 중");
                s.radioSub = obj.optString("radioSub", "-");
                return s;
            }

            String commaIp = obj.optString("discoveredCarrotIp", "");
            int routePts = obj.optInt("routePoints", 0);
            if (!commaIp.isEmpty()) {
                s.commaTone = TONE_OK;
                s.commaValue = "연결됨";
                s.commaSub = commaIp + (routePts > 0 ? " · 경로 " + routePts + "pt" : "");
            } else {
                s.commaTone = TONE_WARN;
                s.commaValue = "찾는 중";
                s.commaSub = "같은 네트워크에서 자동 탐색";
            }

            String gpsStatus = obj.optString("gpsStatus", "GPS 대기 중");
            int satUsed = obj.optInt("gpsSatUsed", -1);
            int satInView = obj.optInt("gpsSatInView", -1);
            if (gpsStatus.contains("위성")) s.gpsTone = TONE_OK;
            else if (gpsStatus.contains("DR")) s.gpsTone = TONE_INFO;
            else s.gpsTone = TONE_WARN;
            s.gpsValue = gpsStatus;
            if (satUsed >= 0 && satInView > 0) {
                int view = Math.max(satUsed, satInView);
                s.gpsSub = "사용 " + satUsed + " / 관측 " + view + "기";
                s.gpsMeterPct = clampPct(satUsed * 100 / view);
            } else {
                s.gpsSub = "브릿지 업데이트 후 상세 표시";
                s.gpsMeterPct = 0;
            }
            s.radioTone = TONE_INFO;
            s.radioIcon = "hotspot";
            s.radioValue = "활성";
            s.radioSub = "상태 업데이트 권장";
            return s;
        } catch (Throwable t) {
            return offlineState("상태 JSON 파싱 대기");
        }
    }

    private static PanelState offlineState(String reason) {
        PanelState s = new PanelState();
        s.commaTone = TONE_WARN;
        s.commaValue = "대기 중";
        s.commaSub = reason;
        s.gpsTone = TONE_WARN;
        s.gpsValue = "대기 중";
        s.gpsSub = "위성 신호 대기 중";
        s.gpsMeterPct = 0;
        s.radioTone = TONE_OFF;
        s.radioIcon = "hotspot";
        s.radioValue = "확인 중";
        s.radioSub = "-";
        return s;
    }

    static void triggerDashboardOverlay() {
        try {
            File f = new File(SHOW_UI_TRIGGER_PATH);
            File p = f.getParentFile();
            if (p != null && !p.exists()) {
                p.mkdirs();
            }
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write("1\n".getBytes(UTF8));
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Bitmap renderDotBitmap(int color, int sz) {
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        c.drawRoundRect(new RectF(0, 0, sz, sz), sz * 0.3f, sz * 0.3f, p);
        return bmp;
    }

    private static Bitmap renderSpeedSignBitmap(int limit, boolean active, int sz) {
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float half = sz / 2f;
        float strokeW = sz * 0.115f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(C_WHITE);
        c.drawCircle(half, half, half - strokeW * 0.5f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(strokeW);
        p.setColor(active ? C_SIGN_RED : C_SIGN_BLUE);
        c.drawCircle(half, half, half - strokeW * 0.55f, p);

        String txt = limit > 0 ? String.valueOf(limit) : "--";
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF111317);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(txt.length() >= 3 ? sz * 0.32f : sz * 0.39f);
        Paint.FontMetrics fm = p.getFontMetrics();
        float baseline = half - (fm.ascent + fm.descent) / 2f;
        c.drawText(txt, half, baseline, p);
        return bmp;
    }

    private static Bitmap renderEventSignBitmap(String kind, int sz) {
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float s = sz / 100f;

        if ("bump".equals(kind) || "school".equals(kind)) {
            Path tri = new Path();
            tri.moveTo(50f * s, 9f * s);
            tri.lineTo(92f * s, 86f * s);
            tri.lineTo(8f * s, 86f * s);
            tri.close();
            p.setStyle(Paint.Style.FILL); p.setColor(0xFFF7C927); canvas.drawPath(tri, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFD12C2C); p.setStrokeWidth(8f * s); canvas.drawPath(tri, p);
            p.setStyle(Paint.Style.FILL);
            if ("bump".equals(kind)) {
                p.setColor(0xFF181818);
                canvas.drawRoundRect(new RectF(20f * s, 70f * s, 80f * s, 77.5f * s), 3.5f * s, 3.5f * s, p);
                Path arch = new Path();
                arch.moveTo(27f * s, 72f * s);
                arch.cubicTo(31f * s, 48f * s, 69f * s, 48f * s, 73f * s, 72f * s);
                arch.close();
                canvas.drawPath(arch, p);
                p.setColor(0xFFF7C927);
                float[][] stripes = {{40, 45, 39, 34, 57}, {52, 57, 51, 46, 55}, {63, 67, 63, 59, 59}};
                for (float[] st : stripes) {
                    Path sp = new Path();
                    sp.moveTo(st[0] * s, st[4] * s);
                    sp.lineTo(st[1] * s, st[4] * s);
                    sp.lineTo(st[2] * s, 70f * s);
                    sp.lineTo(st[3] * s, 70f * s);
                    sp.close();
                    canvas.drawPath(sp, p);
                }
            } else {
                p.setColor(0xFF181818);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(32f * s);
                canvas.drawText("30", 50f * s, 74f * s, p);
            }
        } else if ("fixed".equals(kind)) {
            RectF box = new RectF(8f * s, 8f * s, 92f * s, 92f * s);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF1E1A16); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFEF4444); p.setStrokeWidth(5f * s); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF64748B); canvas.drawRoundRect(new RectF(46f * s, 64f * s, 54f * s, 79f * s), 2f * s, 2f * s, p);
            p.setColor(0xFF475569); canvas.drawRoundRect(new RectF(33f * s, 76f * s, 67f * s, 81.5f * s), 2.75f * s, 2.75f * s, p);
            Path top = new Path();
            top.moveTo(36f * s, 31f * s); top.lineTo(39f * s, 22f * s); top.lineTo(61f * s, 22f * s); top.lineTo(64f * s, 31f * s); top.close();
            p.setColor(0xFFE2E8F0); canvas.drawPath(top, p);
            p.setColor(0xFFEF4444); canvas.drawRoundRect(new RectF(43f * s, 25f * s, 57f * s, 29f * s), 1.5f * s, 1.5f * s, p);
            p.setColor(0xFFF8FAFC); canvas.drawRoundRect(new RectF(23f * s, 31f * s, 77f * s, 66f * s), 8f * s, 8f * s, p);
            p.setColor(0xFFCBD5E1); canvas.drawRoundRect(new RectF(23f * s, 49f * s, 77f * s, 66f * s), 6f * s, 6f * s, p);
            p.setColor(0xFFEF4444); canvas.drawCircle(67.5f * s, 39f * s, 3f * s, p);
            p.setColor(0xFF0F172A); canvas.drawCircle(50f * s, 48.5f * s, 12.5f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFF334155); p.setStrokeWidth(2.5f * s); canvas.drawCircle(50f * s, 48.5f * s, 12.5f * s, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF3B82F6); canvas.drawCircle(50f * s, 48.5f * s, 7.5f * s, p);
            p.setColor(0xFF0F172A); canvas.drawCircle(50f * s, 48.5f * s, 3.4f * s, p);
            p.setColor(0xEBFFFFFF); canvas.drawCircle(47f * s, 45.5f * s, 2.3f * s, p);
        } else if ("mobile".equals(kind)) {
            RectF box = new RectF(8f * s, 8f * s, 92f * s, 92f * s);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF201A13); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            p.setPathEffect(new DashPathEffect(new float[]{12f * s, 6f * s}, 0f));
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFF97316); p.setStrokeWidth(5f * s); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            p.setPathEffect(null);
            p.setColor(0xFF94A3B8); p.setStrokeWidth(5.5f * s);
            canvas.drawLine(47f * s, 54f * s, 27f * s, 82f * s, p);
            canvas.drawLine(53f * s, 54f * s, 73f * s, 82f * s, p);
            p.setColor(0xFF64748B); canvas.drawLine(50f * s, 54f * s, 50f * s, 83f * s, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF475569); canvas.drawRoundRect(new RectF(42f * s, 49f * s, 58f * s, 57f * s), 2f * s, 2f * s, p);
            RectF camBox = new RectF(26f * s, 24f * s, 74f * s, 52f * s);
            p.setColor(0xFFFFF7ED); canvas.drawRoundRect(camBox, 7f * s, 7f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFF97316); p.setStrokeWidth(2.5f * s); canvas.drawRoundRect(camBox, 7f * s, 7f * s, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFB923C); canvas.drawRoundRect(new RectF(59f * s, 30f * s, 68f * s, 35f * s), 1.5f * s, 1.5f * s, p);
            p.setColor(0xFF0F172A); canvas.drawCircle(46f * s, 38f * s, 9.5f * s, p);
            p.setColor(0xFFF97316); canvas.drawCircle(46f * s, 38f * s, 5f * s, p);
            p.setColor(0xEBFFFFFF); canvas.drawCircle(43.5f * s, 35.5f * s, 2f * s, p);
        } else if ("signal".equals(kind)) {
            RectF box = new RectF(8f * s, 8f * s, 92f * s, 92f * s);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF1F1818); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFF59E0B); p.setStrokeWidth(5f * s); canvas.drawRoundRect(box, 20f * s, 20f * s, p);
            RectF sigBox = new RectF(17f * s, 19f * s, 41f * s, 81f * s);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF111827); canvas.drawRoundRect(sigBox, 7f * s, 7f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFF64748B); p.setStrokeWidth(2.5f * s); canvas.drawRoundRect(sigBox, 7f * s, 7f * s, p);
            p.setStyle(Paint.Style.FILL);
            int[] bulbCol = {0xFFEF4444, 0xFFFACC15, 0xFF22C55E};
            int[] glintCol = {0xFFFCA5A5, 0xFFFEF08A, 0xFF86EFAC};
            float[] by = {32f, 50f, 68f};
            for (int i = 0; i < 3; i++) {
                p.setColor(bulbCol[i]); canvas.drawCircle(29f * s, by[i] * s, 6.6f * s, p);
                p.setColor(glintCol[i]); canvas.drawCircle(27f * s, (by[i] - 2f) * s, 1.9f * s, p);
            }
            p.setColor(0xFF64748B); canvas.drawRect(41f * s, 47f * s, 49f * s, 53f * s, p);
            Path top = new Path();
            top.moveTo(55f * s, 34f * s); top.lineTo(58f * s, 26f * s); top.lineTo(73f * s, 26f * s); top.lineTo(76f * s, 34f * s); top.close();
            p.setColor(0xFFE2E8F0); canvas.drawPath(top, p);
            p.setColor(0xFFEF4444); canvas.drawRoundRect(new RectF(60f * s, 28.5f * s, 71f * s, 32f * s), 1.2f * s, 1.2f * s, p);
            p.setColor(0xFFF8FAFC); canvas.drawRoundRect(new RectF(48f * s, 34f * s, 83f * s, 66f * s), 7f * s, 7f * s, p);
            p.setColor(0xFFCBD5E1); canvas.drawRoundRect(new RectF(48f * s, 50f * s, 83f * s, 66f * s), 5.5f * s, 5.5f * s, p);
            p.setColor(0xFF0F172A); canvas.drawCircle(65.5f * s, 49.5f * s, 9.5f * s, p);
            p.setColor(0xFF3B82F6); canvas.drawCircle(65.5f * s, 49.5f * s, 5.3f * s, p);
            p.setColor(0xEBFFFFFF); canvas.drawCircle(63.3f * s, 47.3f * s, 1.7f * s, p);
        } else if ("section".equals(kind)) {
            RectF box = new RectF(6f * s, 12f * s, 94f * s, 88f * s);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF10241E); canvas.drawRoundRect(box, 18f * s, 18f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFF34D399); p.setStrokeWidth(4.5f * s); canvas.drawRoundRect(box, 18f * s, 18f * s, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF1E3A32); canvas.drawRoundRect(new RectF(14f * s, 64f * s, 86f * s, 72f * s), 4f * s, 4f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xCC34D399); p.setStrokeWidth(2.2f * s);
            p.setPathEffect(new DashPathEffect(new float[]{6f * s, 6f * s}, 0f));
            canvas.drawLine(22f * s, 68f * s, 78f * s, 68f * s, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF94A3B8);
            canvas.drawRoundRect(new RectF(22f * s, 34f * s, 27f * s, 66f * s), 2f * s, 2f * s, p);
            canvas.drawRoundRect(new RectF(73f * s, 34f * s, 78f * s, 66f * s), 2f * s, 2f * s, p);
            p.setColor(0xFFF1F5F9);
            canvas.drawRoundRect(new RectF(16f * s, 25f * s, 38f * s, 39f * s), 3.5f * s, 3.5f * s, p);
            canvas.drawRoundRect(new RectF(62f * s, 25f * s, 84f * s, 39f * s), 3.5f * s, 3.5f * s, p);
            p.setColor(0xFF0F172A);
            canvas.drawCircle(29f * s, 32f * s, 4f * s, p); canvas.drawCircle(71f * s, 32f * s, 4f * s, p);
            p.setColor(0xFF34D399);
            canvas.drawCircle(29f * s, 32f * s, 2f * s, p); canvas.drawCircle(71f * s, 32f * s, 2f * s, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f * s);
            canvas.drawLine(39f * s, 49f * s, 61f * s, 49f * s, p);
            Path al = new Path();
            al.moveTo(43f * s, 44f * s); al.lineTo(37f * s, 49f * s); al.lineTo(43f * s, 54f * s);
            canvas.drawPath(al, p);
            Path ar = new Path();
            ar.moveTo(57f * s, 44f * s); ar.lineTo(63f * s, 49f * s); ar.lineTo(57f * s, 54f * s);
            canvas.drawPath(ar, p);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFFA7F3D0);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(12.5f * s);
            canvas.drawText("AVG", 50f * s, 33f * s, p);
        } else {
            Path sh = new Path();
            sh.moveTo(50f * s, 10f * s); sh.lineTo(84f * s, 23f * s); sh.lineTo(84f * s, 50f * s);
            sh.cubicTo(84f * s, 71f * s, 69f * s, 85f * s, 50f * s, 92f * s);
            sh.cubicTo(31f * s, 85f * s, 16f * s, 71f * s, 16f * s, 50f * s);
            sh.lineTo(16f * s, 23f * s); sh.close();
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF162338); canvas.drawPath(sh, p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFF3B82F6); p.setStrokeWidth(5f * s); canvas.drawPath(sh, p);
            Path ck = new Path();
            ck.moveTo(35f * s, 51f * s); ck.lineTo(46f * s, 62f * s); ck.lineTo(67f * s, 39f * s);
            p.setColor(0xFF60A5FA); p.setStrokeWidth(7.5f * s); canvas.drawPath(ck, p);
        }
        return bmp;
    }

    private static String iconSpec(String key) {
        if ("comma".equals(key)) return "M4 12 L20 4 L14 20 L11 13 Z";
        if ("satellite".equals(key)) return "M5 9 L9 5 L13 9 L9 13 Z M11 15 L15 11 L19 15 L15 19 Z M11 9 L13 11 M4 20 Q7.5 19 8 16";
        if ("wifi".equals(key)) return "M2.5 9 Q12 0.5 21.5 9 M5.5 12.5 Q12 6.8 18.5 12.5 M8.5 16 Q12 13 15.5 16 O 12 19.5 1";
        return "O 12 12 2 M7.8 7.8 Q5.3 12 7.8 16.2 M16.2 7.8 Q18.7 12 16.2 16.2 M5 5 Q0.8 12 5 19 M19 5 Q23.2 12 19 19";
    }

    private static Bitmap renderIconBitmap(String key, int color, int sizePx) {
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        float scale = sizePx / 24f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(color);
        paint.setStrokeWidth(2.2f * scale);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);

        Path path = new Path();
        String[] tokens = iconSpec(key).trim().split("\\s+");
        int i = 0;
        while (i < tokens.length) {
            String tok = tokens[i];
            char cmd = tok.charAt(0);
            List<Float> nums = new ArrayList<Float>();
            if (tok.length() > 1) nums.add(Float.valueOf(tok.substring(1)));
            i++;
            while (i < tokens.length && !Character.isLetter(tokens[i].charAt(0))) {
                nums.add(Float.valueOf(tokens[i]));
                i++;
            }
            if (cmd == 'M' && nums.size() == 2) {
                path.moveTo(nums.get(0) * scale, nums.get(1) * scale);
            } else if (cmd == 'L' && nums.size() == 2) {
                path.lineTo(nums.get(0) * scale, nums.get(1) * scale);
            } else if (cmd == 'Q' && nums.size() == 4) {
                path.quadTo(nums.get(0) * scale, nums.get(1) * scale,
                        nums.get(2) * scale, nums.get(3) * scale);
            } else if (cmd == 'O' && nums.size() == 3) {
                path.addCircle(nums.get(0) * scale, nums.get(1) * scale,
                        nums.get(2) * scale, Path.Direction.CW);
            } else if (cmd == 'Z') {
                path.close();
            }
        }
        canvas.drawPath(path, paint);
        return bmp;
    }

    private static Bitmap renderMeterBitmap(int pct, int fillColor, int trackColor, int widthPx, int heightPx) {
        Bitmap bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        float radius = heightPx / 2f;
        p.setColor(trackColor);
        canvas.drawRoundRect(new RectF(0f, 0f, widthPx, heightPx), radius, radius, p);
        int clamped = clampPct(pct);
        if (clamped > 0) {
            float fw = Math.max(heightPx, widthPx * (clamped / 100f));
            p.setColor(fillColor);
            canvas.drawRoundRect(new RectF(0f, 0f, fw, heightPx), radius, radius, p);
        }
        return bmp;
    }

    private static String readFileUtf8(File f, int maxBytes) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                int take = Math.min(n, maxBytes - total);
                if (take > 0) {
                    out.write(buf, 0, take);
                    total += take;
                }
                if (total >= maxBytes) break;
            }
            return new String(out.toByteArray(), UTF8);
        } finally {
            in.close();
        }
    }

    private static int clampPct(int pct) {
        return Math.max(0, Math.min(100, pct));
    }

    private static String nonNull(String s, String def) {
        return (s == null || s.isEmpty()) ? def : s;
    }
}
