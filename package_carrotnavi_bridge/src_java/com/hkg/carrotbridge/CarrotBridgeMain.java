package com.hkg.carrotbridge;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HKG Standard Gen5W (Android 4.4.2 API 19) -> CarrotPilot 7706 Bridge & GitHub Auto-Updater.
 *
 * Features:
 * 1. Real-time parsing of HKMC ClusterService / NavigationCluster / com.mnsoft.navi [Cluster] logs
 *    and periodic dumpsys snapshots of com.hkmc.micom.ClusterService.
 * 2. Full 7-item Speed Camera & Safety Zone (SDI) + Turn-By-Turn (TBT v1) mapping to CarrotPilot's
 *    UDP 7706 JSON schema (CarrotServ.update).
 * 3. Automatic discovery of CarrotPilot via UDP 7705 broadcast listener + /proc/net/arp scan on wlan0.
 * 4. Filtered TBT trace during guidance, with optional full tracing for USB or local diagnostics.
 * 5. Android 4.4.2 GitHub Auto-Updater with custom UDP DNS (8.8.8.8 / 1.1.1.1 to bypass rmnet1 private DNS),
 *    explicit TLSv1.2 + SNI via conscrypt.odex, HTTP redirect support, and SHA-256 verification.
 * 6. MAP Button 3-Press Status Dashboard Overlay (ivi_mode_broadcast KEYCODE_SHORTCUT_MAP / MAP_SHORTCUT
 *    listener + Android System WindowManager Overlay UI).
 */
public class CarrotBridgeMain {

    public static final String BRIDGE_VERSION = "1.3.11";
    public static final long GPS_STALE_TIMEOUT_MS = 2500L;
    public static final int BUMP_HOLD_DIST_M = 6;
    public static final int BUMP_FALLBACK_DEFAULT_DIST_M = 40;
    public static final int BUMP_FALLBACK_MIN_DIST_M = 20;
    public static final int BUMP_FALLBACK_MAX_DIST_M = 150;
    public static final int BUMP_FALLBACK_STEP_M = 10;
    public static final double BUMP_FALLBACK_START_DIST_M = 40.0;
    public static final int SECTION_AVG_RELEASE_MARGIN_KPH = 3;
    public static final int SECTION_AVG_ENGAGE_MARGIN_KPH = 1;
    public static final double SECTION_CALC_MIN_TIME_SEC = 5.0;
    public static final double SECTION_CALC_MIN_DIST_M = 50.0;
    public static final int SAFETY_FACTOR_DEFAULT_PCT = 100;
    public static final int SAFETY_FACTOR_MIN_PCT = 80;
    public static final int SAFETY_FACTOR_MAX_PCT = 120;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset UTF16LE = Charset.forName("UTF-16LE");
    private static final Charset UTF16BE = Charset.forName("UTF-16BE");
    private static final Charset UTF16 = Charset.forName("UTF-16");

    private static final int CARROT_BROADCAST_PORT = 7705;
    private static final int CARROT_TARGET_PORT = 7706;
    private static final int CARROT_ROUTE_TCP_PORT = 7709;
    private static final int CARROT_WEB_HTTP_PORT = 7000;
    public static final int NAVI_ROUTE_MAX_POINTS = 4096;
    public static final String RAM_TMP_DIR = "/dev/hkg_tmp";
    public static final String DUMP_DIR_PATH = RAM_TMP_DIR + "/hkg_tbt_dump";
    public static final String STATUS_FILE_PATH = RAM_TMP_DIR + "/carrotbridge_status.json";
    public static final String SHOW_UI_TRIGGER_PATH = RAM_TMP_DIR + "/carrotbridge_show_ui";
    public static final String CHECK_UPDATE_TRIGGER_PATH = RAM_TMP_DIR + "/carrotbridge_check_update";
    public static final String OTA_RESTART_FLAG_PATH = RAM_TMP_DIR + "/carrotbridge_ota_restart";
    public static final String UPDATE_POPUP_PAYLOAD_PATH = RAM_TMP_DIR + "/carrotbridge_update_popup.txt";
    public static final String SHOW_UPDATE_POPUP_TRIGGER_PATH = RAM_TMP_DIR + "/carrotbridge_show_update_popup";
    public static final String SVC_PID_FILE_PATH = RAM_TMP_DIR + "/carrotbridge_svc.pid";
    public static final String JAVA_PID_FILE_PATH = RAM_TMP_DIR + "/carrotbridge_java.pid";
    public static final String HOTSPOT_PAUSE_FILE_PATH = RAM_TMP_DIR + "/carrotbridge_hotspot_pause";
    public static final String PANEL_TMP_ZIP_PATH = RAM_TMP_DIR + "/carrotbridge_panel_ota.zip";
    public static final String PROCESS_ARGV0 = "com.hkg.carrotbridge";
    static final long TRACE_MAX_BYTES = 512L * 1024L; // 512 KB cap (+ 1 .old generation) in /dev/hkg_tmp
    private static final long TRACE_SAMPLE_MS = 10000L;
    private static final String HMGAPI_DAEMON_BIN = "/system/bin/hmgapid";
    private static final String HMGAPI_PANEL_MOD_ID = "carrotbridge-panel";
    private static final String HMGAPI_PANEL_MOD_JSON = "/data/hmgapi/mods/carrotbridge-panel/mod.json";

    /**
     * Thread-safe navigation state model aggregated from logcat + dumpsys.
     */
    public static final class NavState {
        // Road & Vehicle state
        public int nRoadLimitSpeed = 30;
        public int slifSpeedLimit = 0;
        public int trapSpeedLimit = 0;
        public int segSpeedLimit = 0;
        public int roadcate = 4; // > 1 by default so CarrotPilot speed bump control (roadcate > 1) works on city roads
        public int curRoadClass = 4;
        public int numLanes = 0;

        // SDI (Speed camera / section control / school zone / speed bump)
        public int fixedSpeed = 0;
        public int mobileSpeed = 0;
        public int redlineSpeed = 0;
        public int overSpeedAlarm = 3;
        public int nonSpeed = 0;
        public int warningZone = 0;
        public int warningZone2 = 0;
        public int speedInfoType = 0;
        public int cameraSafetyAlert = 0;
        public int trapBarGraph = 0;
        public int camWarnDistM = 0;
        public long lastCamWarnDistMs = 0L;

        // Speed bump distance tracker (avoids pinning nSdiDist to 60m at 5Hz)
        public boolean bumpActive = false;
        public boolean bumpHadLiveDist = false;
        public int lastBumpLiveDistM = 0;
        public double bumpEstDistM = 0.0;
        public long lastBumpTickMs = 0L;

        // Section speed enforcement (구간단속) popup & 0x4F distance & latched limit
        public int warnPopupInfo = 0;
        public int warnPopupOverDec = 65535;
        public int warnPopupUnderDec = 15;
        public int warnPopupScale = 15;
        public int camPopupDistM = 0;
        public int cam4fOverDec = 65535;
        public int cam4fUnderDec = 0;
        public int cam4fScale = 15;
        public int sectionLatchedSpeed = 0;
        public long lastTrapSpeedMs = 0L;

        // Section average speed smart release tracker (구간단속 평균속도 탄력제어)
        public boolean sectionInsideActive = false;
        public double sectionIntegrDistM = 0.0;
        public double sectionIntegrTimeSec = 0.0;
        public long lastSectionTickMs = 0L;
        public boolean sectionAvgReleased = false;
        public boolean sectionAvgIsEstimated = false;

        // ADAS / SCC_HU_Navi_P camera & section fields
        public int nextCamType = 0;
        public int nextCamDist = 0;
        public int nextCamSpdLimit = 0;
        public int rangeCamInfo = 0;
        public int rangeCamDist = 0;
        public int rangeCamSpdLimit = 0;
        public int rangeCamAvgMovingSpd = 0;
        public int stdPosRangeAvgSpeed = 0;

        // Tollgate
        public int displayTG = 0;
        public int tollGateFee = 0;
        public int tollGateCurrency = 0;

        // Route guidance & TBT state
        public boolean bGuid = false;
        public int operationStatus = 0;
        public int setDestStatus = 0;
        public int offRouteStatus = 0;
        public int naviValidity = 0;

        public String displayTypeName = "NO ROUTE GUIDANCE(COMPASS)";
        public int displayTypeCode = 8;
        public double tbtDirectionDeg = 0.0;
        public int tbtDistM = 0;
        public int remainTurnDistM = 0;
        public int tbtBarGraph = -1;

        public int sccNextTurnType1 = 0;
        public int sccNextTurnDist1 = 0;
        public int sccNextTurnType2 = 0;
        public int sccNextTurnDist2 = 0;

        public int subInfo2Dist1M = 0;
        public int subInfo2Dist2M = 0;

        public String crossroadName = "";
        public String destName = "";
        public String turnListName1 = "";
        public String turnListName2 = "";
        public int turnListType1 = -1;
        public int turnListType2 = -1;
        public int turnListDist1M = 0;
        public int turnListDist2M = 0;

        // Destination remaining distance & time
        public int remainDistM = 0;
        public int remainTimeSec = 0;
        public int subInfoTimeType = 0;
        public long lastLogcatSubInfoMs = 0L;
        public long lastLogcatSubInfo2Ms = 0L;

        // GPS & Current Road
        public double lat = 0.0;
        public double lon = 0.0;
        public long lastGpsFixMs = 0L;
        public double headingDeg = 0.0;
        public double posSpeedKph = 0.0;
        public String posRoadName = "";
        public int gpsFixStatus = 0; // 0=no sat fix, 2=2D, 3=3D
        public int gpsDrStatus = 0;  // 1=dead reckoning (gyro+odo) active
        public boolean inTunnel = false;
        public int gpsSatUsed = -1;   // -1=unknown, >=0=GPS+GLONASS satellites used in fix
        public int gpsSatInView = -1; // -1=unknown, >=0=total satellites in view
        public float gpsMaxSnr = 0.0f;
        public long lastSatUpdateMs = 0L;
        public long lastDirectLocMs = 0L;
        public long lastDumpLocMs = 0L;

        // OEM Destination & Waypoints (from com.mnsoft.navi.action.DestinationInfo & Route_Guide_Status)
        public int routeGuideState = -1; // -1=unknown, 0=none, >0=active guidance (e.g. 1 or 3 on Gen5W)
        public double destLat = 0.0;
        public double destLon = 0.0;
        public String destPoiName = "";
        public double wp1Lat = 0.0;
        public double wp1Lon = 0.0;
        public boolean wp1Passed = true;
        public double wp2Lat = 0.0;
        public double wp2Lon = 0.0;
        public boolean wp2Passed = true;
        public long lastDestUpdateMs = 0L;

        public int carrotIndex = 0;
        public long lastUpdateMs = System.currentTimeMillis();

        private volatile long lastMnsoftLogMs;
        private volatile boolean fullTrace;
        private final LinkedHashMap<String, Long> recentTraceLines = new LinkedHashMap<String, Long>();

        // Only filter diagnostic writes. Repeated input must still refresh live values and timestamps.
        private synchronized boolean shouldTraceLog(String line, long nowMs) {
            if (fullTrace) return true;
            if (!isGuidanceActive() && !line.contains("GuidStatus") && !line.contains("Route_Guide_Status")) {
                return false;
            }
            Long last = recentTraceLines.get(line);
            if (last != null && nowMs >= last && nowMs - last < TRACE_SAMPLE_MS) return false;
            if (last == null && recentTraceLines.size() >= 64) {
                recentTraceLines.remove(recentTraceLines.keySet().iterator().next());
            }
            recentTraceLines.put(line, nowMs);
            return true;
        }

        public synchronized void clearDestinationLocked() {
            destLat = 0.0;
            destLon = 0.0;
            destPoiName = "";
            wp1Lat = 0.0;
            wp1Lon = 0.0;
            wp1Passed = true;
            wp2Lat = 0.0;
            wp2Lon = 0.0;
            wp2Passed = true;
        }

        public synchronized List<double[]> getActiveWaypointsLocked() {
            List<double[]> wps = new ArrayList<double[]>(2);
            if (!wp1Passed && wp1Lat != 0.0 && wp1Lon != 0.0) {
                wps.add(new double[]{wp1Lon, wp1Lat});
            }
            if (!wp2Passed && wp2Lat != 0.0 && wp2Lon != 0.0) {
                wps.add(new double[]{wp2Lon, wp2Lat});
            }
            return wps;
        }

        public synchronized boolean isGuidanceActive() {
            if (bGuid || setDestStatus == 1 || operationStatus == 1 || remainDistM > 0) {
                if (displayTypeCode != 8 && displayTypeCode != 0 && displayTypeCode != 1) {
                    return true;
                }
                return bGuid || setDestStatus == 1 || remainDistM > 0;
            }
            return displayTypeCode != 8 && displayTypeCode != 0 && displayTypeCode != 1
                    && displayTypeCode != 6 && displayTypeCode != 7;
        }
    }

    /**
     * Computed CarrotPilot 7706 packet fields.
     */
    public static final class CarrotPacket {
        public int carrotIndex;
        public long epochTime;
        public String timezone = "Asia/Seoul";
        public int nRoadLimitSpeed = 30;
        public int roadcate = 4;

        public int nSdiType = -1;
        public int nSdiSpeedLimit = 0;
        public int nSdiSection = -1;
        public int nSdiDist = -1;
        public int nSdiBlockType = -1;
        public int nSdiBlockSpeed = 0;
        public int nSdiBlockDist = 0;
        public int nSdiBlockAverageSpeed = 0;

        public int nSdiPlusType = -1;
        public int nSdiPlusSpeedLimit = 0;
        public int nSdiPlusDist = 0;
        public int nSdiPlusBlockType = -1;
        public int nSdiPlusBlockSpeed = 0;
        public int nSdiPlusBlockDist = 0;

        public boolean uiSectionReleased = false;
        public boolean uiSectionAvgEstimated = false;
        public int uiSectionEffectiveLimit = 0;

        public int nTBTDist = 0;
        public int nTBTTurnType = -1;
        public String szTBTMainText = "";
        public String szNearDirName = "";
        public String szFarDirName = "";
        public int nTBTNextRoadWidth = 0;

        public int nTBTDistNext = 0;
        public int nTBTTurnTypeNext = -1;
        public String szTBTMainTextNext = "";
        public boolean nextTurnKnown = false;

        public int nGoPosDist = 0;
        public int nGoPosTime = 0;
        public double goalPosX = 0.0;
        public double goalPosY = 0.0;
        public String szGoalName = "";
        public String szPosRoadName = "";

        public double vpPosPointLat = 0.0;
        public double vpPosPointLon = 0.0;
        public double nPosAngle = 0.0;
        public double nPosSpeed = 0.0;

        public String toJson() {
            StringBuilder sb = new StringBuilder(640);
            sb.append('{');
            appendInt(sb, "carrotIndex", carrotIndex, true);
            appendLong(sb, "epochTime", epochTime);
            appendStr(sb, "timezone", timezone);
            appendInt(sb, "nRoadLimitSpeed", nRoadLimitSpeed, false);
            appendInt(sb, "roadcate", roadcate, false);

            appendInt(sb, "nSdiType", nSdiType, false);
            appendInt(sb, "nSdiSpeedLimit", nSdiSpeedLimit, false);
            appendInt(sb, "nSdiSection", nSdiSection, false);
            appendInt(sb, "nSdiDist", nSdiDist, false);
            appendInt(sb, "nSdiBlockType", nSdiBlockType, false);
            appendInt(sb, "nSdiBlockSpeed", nSdiBlockSpeed, false);
            appendInt(sb, "nSdiBlockDist", nSdiBlockDist, false);
            appendInt(sb, "nSdiBlockAverageSpeed", nSdiBlockAverageSpeed, false);

            appendInt(sb, "nSdiPlusType", nSdiPlusType, false);
            appendInt(sb, "nSdiPlusSpeedLimit", nSdiPlusSpeedLimit, false);
            appendInt(sb, "nSdiPlusDist", nSdiPlusDist, false);
            appendInt(sb, "nSdiPlusBlockType", nSdiPlusBlockType, false);
            appendInt(sb, "nSdiPlusBlockSpeed", nSdiPlusBlockSpeed, false);
            appendInt(sb, "nSdiPlusBlockDist", nSdiPlusBlockDist, false);

            appendInt(sb, "nTBTDist", nTBTDist, false);
            appendInt(sb, "nTBTTurnType", nTBTTurnType, false);
            appendStr(sb, "szTBTMainText", szTBTMainText);
            appendStr(sb, "szNearDirName", szNearDirName);
            appendStr(sb, "szFarDirName", szFarDirName);
            appendInt(sb, "nTBTNextRoadWidth", nTBTNextRoadWidth, false);

            appendInt(sb, "nTBTDistNext", nTBTDistNext, false);
            appendInt(sb, "nTBTTurnTypeNext", nTBTTurnTypeNext, false);
            appendStr(sb, "szTBTMainTextNext", szTBTMainTextNext);

            appendInt(sb, "nGoPosDist", nGoPosDist, false);
            appendInt(sb, "nGoPosTime", nGoPosTime, false);
            appendDouble(sb, "goalPosX", goalPosX, 6);
            appendDouble(sb, "goalPosY", goalPosY, 6);
            appendStr(sb, "szGoalName", szGoalName);
            appendStr(sb, "szPosRoadName", szPosRoadName);

            appendDouble(sb, "vpPosPointLat", vpPosPointLat, 6);
            appendDouble(sb, "vpPosPointLon", vpPosPointLon, 6);
            appendDouble(sb, "nPosAngle", nPosAngle, 1);
            appendDouble(sb, "nPosSpeed", nPosSpeed, 1);
            sb.append('}');
            return sb.toString();
        }

        private static void appendInt(StringBuilder sb, String k, int v, boolean first) {
            if (!first) sb.append(',');
            sb.append('"').append(k).append("\":").append(v);
        }

        private static void appendLong(StringBuilder sb, String k, long v) {
            sb.append(",\"").append(k).append("\":").append(v);
        }

        private static void appendDouble(StringBuilder sb, String k, double v, int decimals) {
            sb.append(",\"").append(k).append("\":");
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                sb.append("0.0");
            } else {
                sb.append(String.format(Locale.US, "%." + decimals + "f", v));
            }
        }

        private static void appendStr(StringBuilder sb, String k, String v) {
            sb.append(",\"").append(k).append("\":\"").append(escapeJson(v == null ? "" : v)).append('"');
        }
    }

    public static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c >= 0x20) {
                        out.append(c);
                    }
                    break;
            }
        }
        return out.toString();
    }

    // =========================================================================
    // PARSERS: LOGCAT (ClusterService, NavigationCluster, Java_Layer, BrdCast)
    // =========================================================================

    private static final Pattern KV_INT_PATTERN = Pattern.compile("([A-Za-z0-9_]+)\\s*:\\s*(-?\\d+)");
    private static final Pattern TAIL_CAM_ALERT_PATTERN = Pattern.compile("cameraSafetyAlert(\\d+)");

    public static void parseLogcatLine(String line, NavState st, File traceFile) {
        parseLogcatLine(line, st, traceFile, System.currentTimeMillis());
    }

    public static void parseLogcatLine(String line, NavState st, File traceFile, long nowMs) {
        if (line == null || line.isEmpty()) return;
        // Ignore rear parking camera popup noise from ExFW
        if (line.contains("CameraPopupOntheScreen") || line.contains("cameraUpdateFlyerIcon")) {
            return;
        }

        boolean interestingForTrace = false;

        synchronized (st) {
            st.lastUpdateMs = nowMs;

            // 1. NaviCluster.updateTBTTrapInfo()
            if (line.contains("updateTBTTrapInfo()")) {
                interestingForTrace = true;
                boolean prevHasCamera = (st.fixedSpeed > 0 || st.mobileSpeed > 0 || st.redlineSpeed > 0
                        || st.speedInfoType > 0 || st.cameraSafetyAlert > 0);
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("fixedSpeed")) st.fixedSpeed = normalizeTrapSpeed(kv.get("fixedSpeed"));
                if (kv.containsKey("mobileSpeed")) st.mobileSpeed = normalizeTrapSpeed(kv.get("mobileSpeed"));
                if (kv.containsKey("redlineSpeed")) st.redlineSpeed = normalizeTrapSpeed(kv.get("redlineSpeed"));
                if (kv.containsKey("overSpeedAlarm")) st.overSpeedAlarm = kv.get("overSpeedAlarm");
                if (kv.containsKey("nonSpeed")) st.nonSpeed = kv.get("nonSpeed");
                if (kv.containsKey("warningZone")) st.warningZone = kv.get("warningZone");
                if (kv.containsKey("warningZone2")) st.warningZone2 = kv.get("warningZone2");
                if (kv.containsKey("barGraphLevel")) st.trapBarGraph = kv.get("barGraphLevel");
                if (kv.containsKey("speedLimit")) st.trapSpeedLimit = normalizeTrapSpeed(kv.get("speedLimit"));
                if (kv.containsKey("speedInfoType")) st.speedInfoType = kv.get("speedInfoType");
                if (kv.containsKey("tollGate")) st.tollGateFee = kv.get("tollGate");
                if (kv.containsKey("tollGateCurrency")) st.tollGateCurrency = kv.get("tollGateCurrency");
                if (kv.containsKey("displayTG")) st.displayTG = kv.get("displayTG");
                if (kv.containsKey("cameraSafetyAlert")) st.cameraSafetyAlert = kv.get("cameraSafetyAlert");

                Matcher mTail = TAIL_CAM_ALERT_PATTERN.matcher(line);
                if (mTail.find()) {
                    st.cameraSafetyAlert = parseIntSafe(mTail.group(1), 0);
                }
                if (st.fixedSpeed > 0) {
                    st.sectionLatchedSpeed = st.fixedSpeed;
                    st.lastTrapSpeedMs = System.currentTimeMillis();
                } else if (st.trapSpeedLimit > 0) {
                    st.sectionLatchedSpeed = st.trapSpeedLimit;
                    st.lastTrapSpeedMs = System.currentTimeMillis();
                }
                boolean nowHasCamera = (st.fixedSpeed > 0 || st.mobileSpeed > 0 || st.redlineSpeed > 0
                        || st.speedInfoType > 0 || st.cameraSafetyAlert > 0);
                if ((prevHasCamera && !nowHasCamera)
                        || (!nowHasCamera && st.warningZone == 0 && st.warningZone2 == 0 && st.nonSpeed == 0)) {
                    st.camWarnDistM = 0;
                }
                refreshRoadLimitLocked(st);
            }
            // 2. NaviCluster.updateSCC_HU_Navi_P()
            else if (line.contains("updateSCC_HU_Navi_P()")) {
                interestingForTrace = true;
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("setDestStatus")) st.setDestStatus = kv.get("setDestStatus");
                // Gen5W real vehicles emit offRouteStatus=7 (3-bit all-1s invalid) for the whole drive; treat as "unknown" (0).
                if (kv.containsKey("offRouteStatus")) st.offRouteStatus = normalizeOffRouteStatus(kv.get("offRouteStatus"));
                if (kv.containsKey("naviValidity")) st.naviValidity = kv.get("naviValidity");
                // nextTurnType1/2 = 31 is the 5-bit all-1s invalid sentinel (NOT a U-turn).
                if (kv.containsKey("nextTurnType1")) st.sccNextTurnType1 = normalizeSccTurnType(kv.get("nextTurnType1"));
                if (kv.containsKey("nextTurnDist1")) {
                    int d1 = kv.get("nextTurnDist1");
                    st.sccNextTurnDist1 = (d1 < 0 || d1 >= 4095) ? 0 : d1;
                }
                if (kv.containsKey("nextTurnType2")) st.sccNextTurnType2 = normalizeSccTurnType(kv.get("nextTurnType2"));
                if (kv.containsKey("nextTurnDist2")) {
                    int d2 = kv.get("nextTurnDist2");
                    st.sccNextTurnDist2 = (d2 < 0 || d2 >= 4095) ? 0 : d2;
                }
                // curLinkCntLane = 15 is the 4-bit all-1s invalid sentinel; keep the last valid lane count.
                if (kv.containsKey("curLinkCntLane")) {
                    int lanes = kv.get("curLinkCntLane");
                    if (lanes > 0 && lanes <= 12) st.numLanes = lanes;
                }
                if (kv.containsKey("curRoadClass")) {
                    st.curRoadClass = kv.get("curRoadClass");
                    updateRoadCateFromClassLocked(st, st.curRoadClass);
                }
                // Filter out all-1s bitfield invalid sentinels (nextCamType=15, nextCamDist=1023, nextCamSpdLimit=15, rangeCamInfo=7, rangeCamDist=65535)
                if (kv.containsKey("nextCamType")) {
                    int ct = kv.get("nextCamType");
                    st.nextCamType = (ct < 0 || ct >= 15) ? 0 : ct;
                }
                if (kv.containsKey("nextCamDist")) {
                    int cd = kv.get("nextCamDist");
                    st.nextCamDist = (cd < 0 || cd >= 1023) ? 0 : cd;
                }
                if (kv.containsKey("nextCamSpdLimit")) {
                    int cs = kv.get("nextCamSpdLimit");
                    st.nextCamSpdLimit = (cs == 15) ? 0 : normalizeTrapSpeed(cs);
                }
                if (kv.containsKey("rangeCamInfo")) {
                    int ri = kv.get("rangeCamInfo");
                    st.rangeCamInfo = (ri < 0 || ri >= 7) ? 0 : ri;
                }
                if (kv.containsKey("rangeCamDist")) {
                    int rd = kv.get("rangeCamDist");
                    st.rangeCamDist = (rd < 0 || rd >= 65535) ? 0 : rd;
                }
                if (kv.containsKey("rangeCamSpdLimit")) {
                    int rs = kv.get("rangeCamSpdLimit");
                    st.rangeCamSpdLimit = (rs == 15) ? 0 : normalizeTrapSpeed(rs);
                    if (st.rangeCamSpdLimit > 0) {
                        st.sectionLatchedSpeed = st.rangeCamSpdLimit;
                        st.lastTrapSpeedMs = System.currentTimeMillis();
                    }
                }
                if (kv.containsKey("rangeCamAvgMovingSpd")) {
                    int avg = kv.get("rangeCamAvgMovingSpd");
                    st.rangeCamAvgMovingSpd = (avg <= 0 || avg >= 255) ? 0 : avg;
                }
            }
            // 3. NaviCluster.updateSTD_POS_P_Info() / updateV2PosData()
            else if (line.contains("updateSTD_POS_P_Info()") || line.contains("updateV2PosData()")) {
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("rangeAvgSpeed")) {
                    int rawAvg = kv.get("rangeAvgSpeed");
                    int avg = (rawAvg <= 0 || rawAvg >= 255) ? 0 : rawAvg;
                    if (avg != st.stdPosRangeAvgSpeed) interestingForTrace = true;
                    st.stdPosRangeAvgSpeed = avg;
                }
            }
            // 4. NaviCluster.updateNaviWarnDist()
            // Note: 2-arg updateNaviWarnDist logs 4 separate lines:
            //   Line 1: warnDistOverDec / warnDistUnderDec / warnDistScale (or overDec / underDec / scale)
            //   Line 2: unit1 / unit2 / unit3
            //   Line 3: popupInfo / popupDistOverDec / popupDistUnderDec
            //   Line 4: popupDistScale
            else if (line.contains("updateNaviWarnDist()")) {
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("warnDistOverDec") || kv.containsKey("overDec")) {
                    interestingForTrace = true;
                    int overDec = kv.containsKey("warnDistOverDec") ? kv.get("warnDistOverDec") : kv.get("overDec");
                    int underDec = kv.containsKey("warnDistUnderDec") ? kv.get("warnDistUnderDec")
                            : (kv.containsKey("underDec") ? kv.get("underDec") : 0);
                    int scale = kv.containsKey("warnDistScale") ? kv.get("warnDistScale")
                            : (kv.containsKey("scale") ? kv.get("scale") : 0);
                    if (overDec < 0 || overDec >= 65535 || scale < 0 || scale >= 15) {
                        st.camWarnDistM = 0;
                    } else {
                        st.camWarnDistM = convertDistToMeters(overDec, underDec, scale, false);
                        st.lastCamWarnDistMs = System.currentTimeMillis();
                    }
                }
                if (kv.containsKey("popupInfo") || kv.containsKey("popupDistOverDec")) {
                    interestingForTrace = true;
                    if (kv.containsKey("popupInfo")) {
                        int pi = kv.get("popupInfo");
                        st.warnPopupInfo = (pi < 0 || pi >= 15) ? 0 : pi;
                    }
                    if (kv.containsKey("popupDistOverDec")) st.warnPopupOverDec = kv.get("popupDistOverDec");
                    if (kv.containsKey("popupDistUnderDec")) st.warnPopupUnderDec = kv.get("popupDistUnderDec");
                    updatePopupDistLocked(st);
                }
                if (kv.containsKey("popupDistScale")) {
                    interestingForTrace = true;
                    st.warnPopupScale = kv.get("popupDistScale");
                    updatePopupDistLocked(st);
                }
            }
            // 5. NaviCluster.updateRemainDis() (Bar-graph countdown distance when bar_graph_level is present; otherwise 0x4F camera/tollgate distance)
            else if (line.contains("updateRemainDis()")) {
                interestingForTrace = true;
                Map<String, Integer> kv = extractIntMap(line);
                int rem = kv.containsKey("remained_distance") ? kv.get("remained_distance") : 65535;
                int under = kv.containsKey("under_decimal") ? kv.get("under_decimal") : 0;
                int unit = kv.containsKey("scale_unit") ? kv.get("scale_unit") : 15;
                if (rem >= 0 && rem < 65535 && unit >= 0 && unit < 15) {
                    if (line.contains("bar_graph_level")) {
                        st.remainTurnDistM = convertDistToMeters(rem, under, unit, false);
                    }
                } else {
                    st.remainTurnDistM = 0;
                }
            }
            // 6. NaviCluster.updateTBTSubInfo2C() (unit: 0=m, 1=km, 15=invalid)
            else if (line.contains("updateTBTSubInfo2C()")) {
                interestingForTrace = true;
                Map<String, Integer> kv = extractIntMap(line);
                int u1 = kv.containsKey("distToPoint1_unit") ? kv.get("distToPoint1_unit") : 15;
                int i1 = kv.containsKey("distToPoint1_I") ? kv.get("distToPoint1_I") : 0;
                int f1 = kv.containsKey("distToPoint1_F") ? kv.get("distToPoint1_F") : 0;
                st.subInfo2Dist1M = (u1 < 0 || u1 >= 15 || i1 >= 65535) ? 0 : convertDistToMeters(i1, f1, u1, false);

                int u2 = kv.containsKey("distToPoint2_unit") ? kv.get("distToPoint2_unit") : 15;
                int i2 = kv.containsKey("distToPoint2_I") ? kv.get("distToPoint2_I") : 0;
                int f2 = kv.containsKey("distToPoint2_F") ? kv.get("distToPoint2_F") : 0;
                st.subInfo2Dist2M = (u2 < 0 || u2 >= 15 || i2 >= 65535) ? 0 : convertDistToMeters(i2, f2, u2, false);
                st.lastLogcatSubInfo2Ms = nowMs;
            }
            // 7. NaviCluster.updateSLIFNaviInformation()
            else if (line.contains("updateSLIFNaviInformation()")) {
                interestingForTrace = true;
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("speedLimit")) {
                    int spd = normalizeTrapSpeed(kv.get("speedLimit"));
                    if (spd > 0 && spd <= 150) st.slifSpeedLimit = spd;
                }
                if (kv.containsKey("timeSpd") && kv.get("timeSpd") == 30 && st.warningZone == 0) {
                    st.warningZone = 2; // School zone 30km/h timed speed
                }
                if (kv.containsKey("linkClass")) {
                    updateRoadCateFromClassLocked(st, kv.get("linkClass"));
                }
                refreshRoadLimitLocked(st);
            }
            // 8. NaviCluster.updateSTD_SEG_E_SPEED5_Info() / updateSTD_SEG_E_Info()
            else if (line.contains("updateSTD_SEG_E")) {
                Map<String, Integer> kv = extractIntMap(line);
                if (kv.containsKey("tunnel")) {
                    st.inTunnel = (kv.get("tunnel") == 1);
                }
                if (kv.containsKey("directionLanes") && kv.get("directionLanes") > 0 && kv.get("directionLanes") <= 12) {
                    st.numLanes = kv.get("directionLanes");
                }
                if (kv.containsKey("speedLimit")) {
                    int spd = normalizeTrapSpeed(kv.get("speedLimit"));
                    if (spd > 0 && spd <= 150) {
                        st.segSpeedLimit = spd;
                        refreshRoadLimitLocked(st);
                    }
                }
            }
            // 9. NavigationCluster: updateTBTSubInfo() distance: 2.7 unit: 1 (0=m, 1=km, 15=invalid)
            else if (line.contains("updateTBTSubInfo()")) {
                interestingForTrace = true;
                double distVal = extractDoubleAfter(line, "distance:");
                int unit = extractIntAfter(line, "unit:", 15);
                if (distVal >= 0.0 && unit >= 0 && unit < 15) {
                    st.remainDistM = convertFloatDistToMeters(distVal, unit, false);
                    st.lastLogcatSubInfoMs = nowMs;
                } else if (unit == 15) {
                    st.remainDistM = 0;
                    st.remainTimeSec = 0;
                    st.lastLogcatSubInfoMs = 0L;
                }
                int arrivalType = extractIntAfter(line, "arrivalTimeType:", -1);
                int hh = extractIntAfter(line, "hour:", -1);
                int mm = extractIntAfter(line, "min:", -1);
                if (arrivalType > 0 && hh >= 0 && mm >= 0) {
                    st.subInfoTimeType = arrivalType;
                    applySubInfoTimeLocked(st, arrivalType, hh, mm);
                }
            }
            // 10. ClusterService: updateTPCrossroadName()::crossroadname is ...
            else if (line.contains("updateTPCrossroadName()::crossroadname is")) {
                interestingForTrace = true;
                int idx = line.indexOf("crossroadname is");
                if (idx >= 0) {
                    String rawName = line.substring(idx + "crossroadname is".length()).trim();
                    if (rawName.isEmpty()) {
                        st.crossroadName = "";
                    } else {
                        String decoded = decodeMnsoftTpString(rawName);
                        if (!decoded.isEmpty() && (!decoded.contains("\uFFFD") || st.crossroadName.isEmpty())) {
                            st.crossroadName = decoded;
                        }
                    }
                }
            }
            else if (line.contains("updateTPCrossroadName::sendClearTP()")) {
                st.crossroadName = "";
            }
            // 11. ClusterService: updateTPFlexibleDestinationName : ...
            else if (line.contains("updateTPFlexibleDestinationName : ")) {
                interestingForTrace = true;
                int idx = line.indexOf("updateTPFlexibleDestinationName : ");
                if (idx >= 0) {
                    String rawName = line.substring(idx + "updateTPFlexibleDestinationName : ".length()).trim();
                    st.destName = decodeMnsoftTpString(rawName);
                }
            }
            // 12. BrdCast: com.mnsoft.navi.GuidStatus
            else if (line.contains("com.mnsoft.navi.GuidStatus")) {
                interestingForTrace = true;
                if (line.contains("bGuid=true")) {
                    st.bGuid = true;
                    if (st.routeGuideState <= 0) {
                        st.routeGuideState = 1;
                    }
                } else if (line.contains("bGuid=false")) {
                    st.bGuid = false;
                    st.routeGuideState = 0;
                    st.clearDestinationLocked();
                    st.tbtDistM = 0;
                    st.remainTurnDistM = 0;
                    st.sccNextTurnDist1 = 0;
                    st.sccNextTurnType1 = 0;
                    st.subInfo2Dist1M = 0;
                    st.subInfo2Dist2M = 0;
                    st.lastLogcatSubInfoMs = 0L;
                    st.lastLogcatSubInfo2Ms = 0L;
                    st.crossroadName = "";
                }
            }
            // 12b. BrdCast: com.mnsoft.navi.action.Route_Guide_Status
            else if (line.contains("Route_Guide_Status")) {
                interestingForTrace = true;
                Map<String, Object> extras = parseBrdCastBundleMap(line);
                int rgs = parseExtraInt(extras.get("ROUTE_GUIDE_STATE"), -1);
                if (rgs >= 0) {
                    applyRouteGuideStateLocked(st, rgs, traceFile);
                }
            }
            // 12c. BrdCast: com.mnsoft.navi.action.DestinationInfo
            else if (line.contains("DestinationInfo")) {
                interestingForTrace = true;
                if (canAcceptDestinationLocked(st)) {
                    Map<String, Object> extras = parseBrdCastBundleMap(line);
                    applyDestinationExtrasMap(st, extras, traceFile);
                }
            }
            // 13. BrdCast: com.hkmc.telematics.gis.action.NAVI_GPS_CHANGED
            else if (line.contains("NAVI_GPS_CHANGED")) {
                Map<String, Object> gpsExtras = parseBrdCastBundleMap(line);
                Object latObj = getGpsExtra(gpsExtras, "LAT");
                Object lonObj = getGpsExtra(gpsExtras, "LON");
                double lat = latObj != null ? parseExtraDouble(latObj) : extractDoubleAfter(line, "LAT=");
                double lon = lonObj != null ? parseExtraDouble(lonObj) : extractDoubleAfter(line, "LON=");
                Object hdgObj = getGpsExtra(gpsExtras, "HEADING");
                double hdg = hdgObj != null ? parseExtraDouble(hdgObj) : extractDoubleAfter(line, "HEADING=");
                if (lat > 30.0 && lat < 45.0 && lon > 120.0 && lon < 135.0) {
                    st.lat = lat;
                    st.lon = lon;
                    st.lastGpsFixMs = nowMs;
                    if (st.gpsFixStatus == 0 && st.gpsDrStatus == 0) {
                        st.gpsFixStatus = st.inTunnel ? 0 : 3;
                        st.gpsDrStatus = st.inTunnel ? 1 : 0;
                    }
                } else if (latObj != null || line.contains("LAT=")) {
                    st.lastGpsFixMs = 0L;
                }
                if (hdg >= 0.0 && hdg <= 360.0 && (hdgObj != null || line.contains("HEADING="))) {
                    st.headingDeg = normalizeHeadingDeg(hdg);
                }
                Object adminObj = getGpsExtra(gpsExtras, "ADMINNAME");
                String admin = adminObj != null ? adminObj.toString().trim() : extractBundleStr(line, "ADMINNAME=");
                if (!admin.isEmpty()) {
                    st.posRoadName = admin;
                }
            }
            // 14. I/Java_Layer: [Cluster] plain-text logs from com.mnsoft.navi (enabled via Eng.LogSetting)
            else if (line.contains("[Cluster]") || line.contains("[IL TBT") || line.contains("[TP ")) {
                boolean parsed = parseMnsoftClusterLogLocked(line, st, nowMs);
                if (parsed) st.lastMnsoftLogMs = nowMs;
                interestingForTrace = parsed || st.fullTrace;
            }
        }

        if (interestingForTrace && traceFile != null && st.shouldTraceLog(line, nowMs)) {
            appendTraceLine(traceFile, "LOG: " + line);
        }
    }

    public static double normalizeNaviCoord(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw) || raw == 0.0) {
            return 0.0;
        }
        double deg = Math.abs(raw) > 1000.0 ? (raw / 360000.0) : raw;
        if (Math.abs(deg) > 180.0 || Math.abs(deg) < 0.001) {
            return 0.0;
        }
        return deg;
    }

    private static double firstValidNaviCoord(double primary, double display) {
        double p = normalizeNaviCoord(primary);
        if (p != 0.0) {
            return p;
        }
        return normalizeNaviCoord(display);
    }

    private static double parseExtraDouble(Object val) {
        if (val == null) {
            return 0.0;
        }
        if (val instanceof Number) {
            return ((Number) val).doubleValue();
        }
        try {
            return Double.parseDouble(val.toString().trim());
        } catch (Exception ignored) {
            return 0.0;
        }
    }

    private static int parseExtraInt(Object val, int fallback) {
        if (val == null) {
            return fallback;
        }
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        try {
            return Integer.parseInt(val.toString().trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static boolean parseExtraBool(Object val) {
        if (val == null) {
            return false;
        }
        if (val instanceof Boolean) {
            return ((Boolean) val).booleanValue();
        }
        String s = val.toString().trim().toLowerCase(Locale.US);
        return "true".equals(s) || "1".equals(s);
    }

    private static void applyRouteGuideStateLocked(NavState st, int state, File traceFile) {
        int prev = st.routeGuideState;
        st.routeGuideState = state;
        if (state == 0) {
            st.clearDestinationLocked();
            st.subInfo2Dist1M = 0;
            st.subInfo2Dist2M = 0;
            st.lastLogcatSubInfoMs = 0L;
            st.lastLogcatSubInfo2Ms = 0L;
        }
        if (traceFile != null && prev != state) {
            appendTraceLine(traceFile, "ROUTE_GUIDE_STATE: " + prev + " -> " + state);
        }
    }

    private static final String MNSOFT_EXTRA_PREFIX = "com.mnsoft.navi.action.extra.";
    private static final String HKMC_GIS_EXTRA_PREFIX = "com.hkmc.telematics.gis.extra.";

    private static Object getPrefixedExtra(Map<String, Object> extras, String prefix, String shortKey) {
        if (extras == null || shortKey == null) {
            return null;
        }
        Object v = extras.get(prefix + shortKey);
        return v != null ? v : extras.get(shortKey);
    }

    private static Object getNaviExtra(Map<String, Object> extras, String shortKey) {
        return getPrefixedExtra(extras, MNSOFT_EXTRA_PREFIX, shortKey);
    }

    private static Object getGpsExtra(Map<String, Object> extras, String shortKey) {
        return getPrefixedExtra(extras, HKMC_GIS_EXTRA_PREFIX, shortKey);
    }

    public static void applyDestinationExtrasMap(NavState st, Map<String, Object> extras, File traceFile) {
        if (st == null || extras == null || extras.isEmpty()) {
            return;
        }
        double lat = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LAT")), parseExtraDouble(getNaviExtra(extras, "LAT.Display")));
        double lon = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LON")), parseExtraDouble(getNaviExtra(extras, "LON.Display")));
        double wp1Lat = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LAT.waypoint1")), parseExtraDouble(getNaviExtra(extras, "LAT.waypoint1.Display")));
        double wp1Lon = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LON.waypoint1")), parseExtraDouble(getNaviExtra(extras, "LON.waypoint1.Display")));
        double wp2Lat = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LAT.waypoint2")), parseExtraDouble(getNaviExtra(extras, "LAT.waypoint2.Display")));
        double wp2Lon = firstValidNaviCoord(parseExtraDouble(getNaviExtra(extras, "LON.waypoint2")), parseExtraDouble(getNaviExtra(extras, "LON.waypoint2.Display")));

        boolean wp1Valid = Math.abs(wp1Lat) > 0.1 && Math.abs(wp1Lat) <= 90.0 && Math.abs(wp1Lon) > 0.1 && Math.abs(wp1Lon) <= 180.0;
        boolean wp2Valid = Math.abs(wp2Lat) > 0.1 && Math.abs(wp2Lat) <= 90.0 && Math.abs(wp2Lon) > 0.1 && Math.abs(wp2Lon) <= 180.0;

        Object poiObj = getNaviExtra(extras, "PoiName");
        String poi = poiObj != null ? poiObj.toString().trim() : "";
        if (poi.isEmpty()) {
            Object addrObj = getNaviExtra(extras, "Address");
            poi = addrObj != null ? addrObj.toString().trim() : "";
        }
        boolean wp1Passed = parseExtraBool(getNaviExtra(extras, "Passed.waypoint1"));
        boolean wp2Passed = parseExtraBool(getNaviExtra(extras, "Passed.waypoint2"));

        boolean destValid = Math.abs(lat) > 0.1 && Math.abs(lat) <= 90.0 && Math.abs(lon) > 0.1 && Math.abs(lon) <= 180.0;
        if (!destValid) {
            return;
        }

        boolean changed = Math.abs(st.destLat - lat) > 1e-6
                || Math.abs(st.destLon - lon) > 1e-6
                || st.wp1Passed != wp1Passed
                || st.wp2Passed != wp2Passed
                || Math.abs(st.wp1Lat - (wp1Valid ? wp1Lat : 0.0)) > 1e-6
                || Math.abs(st.wp1Lon - (wp1Valid ? wp1Lon : 0.0)) > 1e-6
                || Math.abs(st.wp2Lat - (wp2Valid ? wp2Lat : 0.0)) > 1e-6
                || Math.abs(st.wp2Lon - (wp2Valid ? wp2Lon : 0.0)) > 1e-6
                || (!poi.isEmpty() && !poi.equals(st.destPoiName));

        st.destLat = lat;
        st.destLon = lon;
        if (!poi.isEmpty()) {
            st.destPoiName = poi;
        }
        st.wp1Lat = wp1Valid ? wp1Lat : 0.0;
        st.wp1Lon = wp1Valid ? wp1Lon : 0.0;
        st.wp1Passed = wp1Passed;
        st.wp2Lat = wp2Valid ? wp2Lat : 0.0;
        st.wp2Lon = wp2Valid ? wp2Lon : 0.0;
        st.wp2Passed = wp2Passed;
        st.lastDestUpdateMs = System.currentTimeMillis();

        if (traceFile != null && changed) {
            appendTraceLine(traceFile, String.format(Locale.US,
                    "DEST_INFO: poi=%s lat=%.6f lon=%.6f wp1=(%.6f,%.6f,p=%s) wp2=(%.6f,%.6f,p=%s)",
                    st.destPoiName, st.destLat, st.destLon,
                    st.wp1Lat, st.wp1Lon, String.valueOf(st.wp1Passed),
                    st.wp2Lat, st.wp2Lon, String.valueOf(st.wp2Passed)));
        }
    }

    public static Map<String, Object> parseBrdCastBundleMap(String line) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        if (line == null || line.isEmpty()) {
            return map;
        }
        String body = line;
        int bStart = line.indexOf("Bundle[{");
        if (bStart >= 0) {
            int valStart = bStart + "Bundle[{".length();
            int bEnd = line.indexOf("}]", valStart);
            body = (bEnd > valStart) ? line.substring(valStart, bEnd) : line.substring(valStart);
        }

        int n = body.length();
        int i = 0;
        while (i < n) {
            while (i < n && (body.charAt(i) == ' ' || body.charAt(i) == ',' || body.charAt(i) == ';')) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int eqIdx = body.indexOf('=', i);
            if (eqIdx < 0) {
                break;
            }
            String rawKey = body.substring(i, eqIdx).trim();
            int lastSpace = rawKey.lastIndexOf(' ');
            String key = lastSpace >= 0 ? rawKey.substring(lastSpace + 1) : rawKey;
            if (!isBundleKeyToken(key)) {
                i = eqIdx + 1;
                continue;
            }

            int valStart = eqIdx + 1;
            int valEnd = n;
            int searchPos = valStart;
            while (searchPos < n) {
                int commaIdx = body.indexOf(", ", searchPos);
                if (commaIdx < 0) {
                    break;
                }
                int afterComma = commaIdx + 2;
                int nextEq = body.indexOf('=', afterComma);
                if (nextEq > afterComma && isBundleKeyToken(body.substring(afterComma, nextEq).trim())) {
                    valEnd = commaIdx;
                    break;
                }
                searchPos = afterComma;
            }

            String val = body.substring(valStart, valEnd).trim();
            map.put(key, val);
            i = (valEnd < n) ? (valEnd + 2) : n;
        }
        return map;
    }

    private static boolean isBundleKeyToken(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean canAcceptDestinationLocked(NavState st) {
        return (st.routeGuideState > 0) || (st.routeGuideState < 0 && st.isGuidanceActive());
    }

    private static void pollNaviStickyBroadcasts(NavState st, File traceFile) {
        try {
            Map<String, Object> rgsExtras = readStickyBroadcastExtras("com.mnsoft.navi.action.Route_Guide_Status");
            boolean rgsKnown = false;
            if (rgsExtras != null && rgsExtras.containsKey("ROUTE_GUIDE_STATE")) {
                int rgs = parseExtraInt(rgsExtras.get("ROUTE_GUIDE_STATE"), -1);
                if (rgs >= 0) {
                    rgsKnown = true;
                    synchronized (st) {
                        applyRouteGuideStateLocked(st, rgs, traceFile);
                    }
                }
            }
            if (!rgsKnown) {
                Map<String, Object> guidExtras = readStickyBroadcastExtras("com.mnsoft.navi.GuidStatus");
                if (guidExtras != null && guidExtras.containsKey("bGuid")) {
                    boolean active = parseExtraBool(guidExtras.get("bGuid"));
                    synchronized (st) {
                        st.bGuid = active;
                        if (active && st.routeGuideState <= 0) {
                            st.routeGuideState = 1;
                        } else if (!active) {
                            st.routeGuideState = 0;
                            st.clearDestinationLocked();
                        }
                    }
                }
            }

            boolean allowDest;
            synchronized (st) {
                allowDest = canAcceptDestinationLocked(st);
            }
            if (!allowDest) {
                return;
            }

            Map<String, Object> destExtras = readStickyBroadcastExtras("com.mnsoft.navi.action.DestinationInfo");
            if (destExtras != null && !destExtras.isEmpty()) {
                synchronized (st) {
                    if (canAcceptDestinationLocked(st)) {
                        applyDestinationExtrasMap(st, destExtras, traceFile);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readStickyBroadcastExtras(String action) {
        try {
            Class<?> amnClass = Class.forName("android.app.ActivityManagerNative");
            Object am = amnClass.getMethod("getDefault").invoke(null);
            if (am == null) {
                return null;
            }
            Class<?> iAppThreadClass = Class.forName("android.app.IApplicationThread");
            Class<?> iIntentReceiverClass = Class.forName("android.content.IIntentReceiver");
            Class<?> intentFilterClass = Class.forName("android.content.IntentFilter");
            Object filter = intentFilterClass.getConstructor(String.class).newInstance(action);

            Class<?> iamClass = Class.forName("android.app.IActivityManager");
            java.lang.reflect.Method regMethod = iamClass.getMethod(
                    "registerReceiver",
                    iAppThreadClass,
                    String.class,
                    iIntentReceiverClass,
                    intentFilterClass,
                    String.class,
                    int.class);
            Object intent = regMethod.invoke(am, null, null, null, filter, null, 0);
            if (intent == null) {
                return null;
            }
            Object extras = intent.getClass().getMethod("getExtras").invoke(intent);
            if (extras == null) {
                return null;
            }
            Object keySetObj = extras.getClass().getMethod("keySet").invoke(extras);
            if (!(keySetObj instanceof Set<?>)) {
                return null;
            }
            java.lang.reflect.Method getMethod = extras.getClass().getMethod("get", String.class);
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            for (Object keyObj : (Set<?>) keySetObj) {
                if (keyObj instanceof String) {
                    String k = (String) keyObj;
                    map.put(k, getMethod.invoke(extras, k));
                }
            }
            return map;
        } catch (Throwable t) {
            if (!(t instanceof ClassNotFoundException)) {
                long now = System.currentTimeMillis();
                if (now - lastStickyErrLogMs > 60000L) {
                    lastStickyErrLogMs = now;
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    System.out.println("[CarrotBridge] Sticky read warning (" + action + "): " + cause);
                }
            }
            return null;
        }
    }

    private static volatile long lastStickyErrLogMs = 0L;

    public static boolean applyLocationValues(
            NavState st,
            double lat,
            double lon,
            float bearingDeg,
            float gnssHeadingDeg,
            float speedMps,
            long locElapsedNs,
            long sysElapsedNs,
            String provider,
            long nowMs,
            File traceFile) {
        return applyLocationValues(st, lat, lon, bearingDeg, gnssHeadingDeg, speedMps,
                locElapsedNs, sysElapsedNs, provider, nowMs, traceFile, 3, 0);
    }

    public static boolean applyLocationValues(
            NavState st,
            double lat,
            double lon,
            float bearingDeg,
            float gnssHeadingDeg,
            float speedMps,
            long locElapsedNs,
            long sysElapsedNs,
            String provider,
            long nowMs,
            File traceFile,
            int gpsFixStatus,
            int gpsDrStatus) {
        if (st == null || Double.isNaN(lat) || Double.isInfinite(lat)
                || Double.isNaN(lon) || Double.isInfinite(lon)) {
            return false;
        }
        if (Math.abs(lat) <= 0.1 || Math.abs(lat) > 90.0
                || Math.abs(lon) <= 0.1 || Math.abs(lon) > 180.0) {
            return false;
        }
        if (locElapsedNs > 0L && sysElapsedNs >= locElapsedNs) {
            long ageMs = (sysElapsedNs - locElapsedNs) / 1000000L;
            if (ageMs > 20000L) {
                return false;
            }
        }
        synchronized (st) {
            boolean firstOrRecovered = (st.lat == 0.0 || st.lon == 0.0
                    || (st.lastGpsFixMs > 0L && (nowMs - st.lastGpsFixMs) > 10000L));
            st.lat = lat;
            st.lon = lon;
            st.lastGpsFixMs = nowMs;
            st.gpsFixStatus = gpsFixStatus;
            st.gpsDrStatus = gpsDrStatus;

            float hdg = bearingDeg > 0.0f ? bearingDeg : gnssHeadingDeg;
            if (hdg > 0.0f && hdg <= 360.0f) {
                st.headingDeg = normalizeHeadingDeg(hdg);
            }
            if ((nowMs - discoveredCarrotTimeMs) > 5000L
                    && speedMps >= 0.0f && !Float.isNaN(speedMps)) {
                st.posSpeedKph = speedMps * 3.6;
            }
            if (firstOrRecovered && traceFile != null) {
                appendTraceLine(traceFile, String.format(Locale.US,
                        "GPS_LOCK: provider=%s lat=%.6f lon=%.6f hdg=%.1f fix=%d dr=%d",
                        provider != null ? provider : "unknown", lat, lon, st.headingDeg, gpsFixStatus, gpsDrStatus));
            }
        }
        return true;
    }

    private static final Pattern AndroidDurationPattern = Pattern.compile("(\\d+)(ms|[dhms])");
    private static final Pattern DumpsysLocPattern = Pattern.compile(
            "Location\\[([A-Za-z0-9_]+)\\s+(-?\\d+(?:\\.\\d+)?),(-?\\d+(?:\\.\\d+)?)\\b(.*)$");
    private static final Pattern DumpsysSatPattern = Pattern.compile("\\bsatellites\\s*=\\s*(\\d+)");
    private static final Pattern DumpsysEtPattern = Pattern.compile("\\bet=([^\\s\\]]+)");
    private static volatile Object registeredGpsStatusBinder = null;
    private static volatile long lastGpsStatusRegAttemptMs = 0L;
    private static long lastGpsStatusWarningMs;

    /** Returns 0 = waiting/stale, 1 = DR / tunnel DR active, 2 = satellite fix (2D/3D). */
    public static int getGpsStatusState(NavState st, long nowMs) {
        if (st == null) {
            return 0;
        }
        synchronized (st) {
            if (!isGpsFresh(st, nowMs)) {
                return 0;
            }
            if (st.gpsFixStatus >= 2 && !st.inTunnel) {
                return 2;
            }
            return 1;
        }
    }

    private static boolean isSatFreshLocked(NavState st, long nowMs) {
        return st.lastSatUpdateMs > 0L && (nowMs - st.lastSatUpdateMs) <= 10000L;
    }

    private static String formatSatBadgeLocked(NavState st, long nowMs) {
        if (!isSatFreshLocked(st, nowMs) || st.gpsSatUsed < 0) {
            return "";
        }
        if (st.gpsSatInView > 0) {
            return st.gpsSatUsed + "/" + Math.max(st.gpsSatUsed, st.gpsSatInView) + "기";
        }
        return st.gpsSatUsed + "기";
    }

    public static String formatGpsChipText(NavState st, long nowMs) {
        if (st == null) {
            return "GPS 대기 중";
        }
        synchronized (st) {
            boolean satFresh = isSatFreshLocked(st, nowMs);
            int state = getGpsStatusState(st, nowMs);
            if (state == 0) {
                if (satFresh && st.gpsSatInView > 0) {
                    return "GPS 대기 · 0/" + st.gpsSatInView + "기";
                }
                return "GPS 대기 중";
            }
            String base;
            if (state == 2) {
                base = st.gpsFixStatus == 2 ? "GPS 위성(2D)" : "GPS 위성(3D)";
            } else {
                base = st.inTunnel ? "GPS 터널 DR" : "GPS 추측(DR)";
            }
            if (satFresh && st.gpsSatUsed >= 0) {
                return base + " · " + st.gpsSatUsed + "기";
            }
            return base;
        }
    }

    public static String formatGpsDetailText(NavState st, long nowMs) {
        if (st == null) {
            return "수신 대기 중";
        }
        synchronized (st) {
            boolean satFresh = isSatFreshLocked(st, nowMs);
            int state = getGpsStatusState(st, nowMs);
            if (state == 0) {
                if (satFresh && st.gpsSatInView > 0) {
                    return "수신 대기 중 (관측 " + st.gpsSatInView + "기)";
                }
                return "수신 대기 중";
            }
            String satBadge = formatSatBadgeLocked(st, nowMs);
            String modeLabel;
            if (state == 2) {
                String kind = st.gpsFixStatus == 2 ? "2D" : "3D";
                modeLabel = satBadge.isEmpty() ? ("위성(" + kind + ")") : ("위성(" + kind + " · " + satBadge + ")");
            } else if (st.inTunnel) {
                modeLabel = satBadge.isEmpty() ? "터널 DR 보정" : ("터널 DR(" + satBadge + ")");
            } else {
                modeLabel = satBadge.isEmpty() ? "추측항법(DR)" : ("추측DR(" + satBadge + ")");
            }
            return String.format(Locale.US, "%s · %.4f, %.4f · %.0f°",
                    modeLabel, st.lat, st.lon, normalizeHeadingDeg(st.headingDeg));
        }
    }

    // ---- Dashboard v2 GPS texts (top chip / connection tile / settings diagnostics) ----

    private static String gpsStateLabelLocked(NavState st, int state) {
        if (state == 2) return st.gpsFixStatus == 2 ? "위성 2D" : "위성 3D";
        if (state == 1) return st.inTunnel ? "터널 DR" : "추측 DR";
        return "대기 중";
    }

    /** Top chip: satellites used in the fix ("9기"), or "--" without fresh satellite data. */
    public static String formatGpsSatUsedText(NavState st, long nowMs) {
        if (st == null) return "--";
        synchronized (st) {
            if (!isSatFreshLocked(st, nowMs) || st.gpsSatUsed < 0) return "--";
            return st.gpsSatUsed + "기";
        }
    }

    /** Connection tile value: "위성 3D · 9기" / "터널 DR · 0기" / "대기 중 · 0/5기". */
    public static String formatGpsTileValue(NavState st, long nowMs) {
        if (st == null) return "대기 중";
        synchronized (st) {
            int state = getGpsStatusState(st, nowMs);
            String label = gpsStateLabelLocked(st, state);
            if (!isSatFreshLocked(st, nowMs) || st.gpsSatUsed < 0) return label;
            if (state == 0 && st.gpsSatInView > 0) return label + " · " + st.gpsSatUsed + "/" + st.gpsSatInView + "기";
            return label + " · " + st.gpsSatUsed + "기";
        }
    }

    /** Connection tile sub line. */
    public static String formatGpsTileSub(NavState st, long nowMs) {
        if (st == null) return "위성 신호를 기다리는 중";
        synchronized (st) {
            int state = getGpsStatusState(st, nowMs);
            boolean satFresh = isSatFreshLocked(st, nowMs);
            if (state == 1) return "차속과 방향으로 위치 추정";
            if (state == 0) {
                return (satFresh && st.gpsSatInView > 0)
                        ? ("관측 " + st.gpsSatInView + "기 · 위치 고정 전") : "위성 신호를 기다리는 중";
            }
            if (!satFresh || st.gpsSatUsed < 0) {
                return String.format(Locale.US, "%.4f, %.4f", st.lat, st.lon);
            }
            StringBuilder sb = new StringBuilder("사용 ").append(st.gpsSatUsed);
            if (st.gpsSatInView > 0) sb.append(" / 관측 ").append(Math.max(st.gpsSatUsed, st.gpsSatInView));
            sb.append("기");
            if (st.gpsMaxSnr > 0f) sb.append(" · 최대 신호 ").append(Math.round(st.gpsMaxSnr)).append(" dB");
            return sb.toString();
        }
    }

    /** Connection tile meter: satellites used / in view, 0..100. */
    public static int gpsSatMeterPct(NavState st, long nowMs) {
        if (st == null) return 0;
        synchronized (st) {
            if (!isSatFreshLocked(st, nowMs) || st.gpsSatUsed <= 0) return 0;
            int view = Math.max(st.gpsSatUsed, st.gpsSatInView);
            return view > 0 ? Math.min(100, st.gpsSatUsed * 100 / view) : 0;
        }
    }

    /** Settings diagnostics: "위성 3D · 사용 9 / 관측 13기 · 41 dB-Hz". */
    public static String formatGpsDiagStatus(NavState st, long nowMs) {
        if (st == null) return "대기 중";
        synchronized (st) {
            int state = getGpsStatusState(st, nowMs);
            String label = gpsStateLabelLocked(st, state);
            if (!isSatFreshLocked(st, nowMs) || st.gpsSatUsed < 0) return label;
            StringBuilder sb = new StringBuilder(label).append(" · 사용 ").append(st.gpsSatUsed);
            if (st.gpsSatInView > 0) sb.append(" / 관측 ").append(Math.max(st.gpsSatUsed, st.gpsSatInView));
            sb.append("기");
            if (st.gpsMaxSnr > 0f) sb.append(" · ").append(Math.round(st.gpsMaxSnr)).append(" dB-Hz");
            return sb.toString();
        }
    }

    /** Settings diagnostics: "36.6358, 127.4895 · 83°", or "-" while waiting for a fix. */
    public static String formatGpsPosition(NavState st, long nowMs) {
        if (st == null) return "-";
        synchronized (st) {
            if (getGpsStatusState(st, nowMs) == 0) return "-";
            return String.format(Locale.US, "%.4f, %.4f · %.0f°", st.lat, st.lon, normalizeHeadingDeg(st.headingDeg));
        }
    }

    /** Dashboard v2 overall health chip: 0 = 정상, 1 = 확인 필요 (콤마 미연결 or GPS 대기), 2 = 전송 꺼짐. */
    static int computeDashHealth(boolean txOn, boolean commaAlive, int gpsState) {
        if (!txOn) return 2;
        return (!commaAlive || gpsState == 0) ? 1 : 0;
    }

    public static void applySvStatus(
            NavState st, int svCount, float[] snrs, int usedInFixMask, int glonassUsedInFixMask, long nowMs) {
        if (st == null) {
            return;
        }
        int used = Integer.bitCount(usedInFixMask) + Integer.bitCount(glonassUsedInFixMask);
        int inView = Math.max(used, Math.max(0, svCount));
        float maxSnr = 0.0f;
        if (snrs != null && svCount > 0) {
            int n = Math.min(svCount, snrs.length);
            for (int i = 0; i < n; i++) {
                float s = snrs[i];
                if (!Float.isNaN(s) && s > maxSnr && s < 100.0f) {
                    maxSnr = s;
                }
            }
        }
        synchronized (st) {
            st.gpsSatUsed = used;
            st.gpsSatInView = inView;
            st.gpsMaxSnr = maxSnr;
            st.lastSatUpdateMs = nowMs;
        }
    }

    public static boolean verifyNmeaChecksum(String sentence) {
        if (sentence == null) {
            return false;
        }
        String t = sentence.trim();
        if (!t.startsWith("$") || t.length() < 6) {
            return false;
        }
        int star = t.indexOf('*');
        if (star < 0) {
            return true;
        }
        if (star + 3 > t.length()) {
            return false;
        }
        int xorVal = 0;
        for (int i = 1; i < star; i++) {
            xorVal ^= (t.charAt(i) & 0xFF);
        }
        try {
            int expected = Integer.parseInt(t.substring(star + 1, star + 3), 16);
            return xorVal == expected;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static double parseNmeaCoord(String ddmm, String hemi) {
        if (ddmm == null || hemi == null || ddmm.isEmpty() || hemi.isEmpty()) {
            return Double.NaN;
        }
        try {
            int dot = ddmm.indexOf('.');
            int intLen = (dot >= 0) ? dot : ddmm.length();
            if (intLen < 3) {
                return Double.NaN;
            }
            int degDigits = intLen - 2;
            double deg = Double.parseDouble(ddmm.substring(0, degDigits));
            double mins = Double.parseDouble(ddmm.substring(degDigits));
            double dec = deg + (mins / 60.0);
            char h = Character.toUpperCase(hemi.charAt(0));
            if (h == 'S' || h == 'W') {
                dec = -dec;
            } else if (h != 'N' && h != 'E') {
                return Double.NaN;
            }
            return dec;
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    public static void parseNmeaSentence(NavState st, String rawNmea, long nowMs, File traceFile) {
        if (st == null || rawNmea == null || !verifyNmeaChecksum(rawNmea)) {
            return;
        }
        String t = rawNmea.trim();
        int star = t.indexOf('*');
        String body = (star > 1 ? t.substring(1, star) : t.substring(1));
        String[] f = body.split(",", -1);
        if (f.length == 0) {
            return;
        }
        String type = f[0];
        if (type.endsWith("GGA") && f.length > 7) {
            int fixQual = parseIntSafe(f[6], -1);
            int numSat = parseIntSafe(f[7], -1);
            synchronized (st) {
                if (fixQual == 6) {
                    st.gpsDrStatus = 1;
                } else if (fixQual == 1 || fixQual == 2) {
                    st.gpsDrStatus = 0;
                    if (st.gpsFixStatus == 0) {
                        st.gpsFixStatus = 3;
                    }
                }
                if (numSat >= 0 && (nowMs - st.lastSatUpdateMs) > 2500L) {
                    st.gpsSatUsed = numSat;
                    if (st.gpsSatInView < numSat) {
                        st.gpsSatInView = numSat;
                    }
                    st.lastSatUpdateMs = nowMs;
                }
            }
        } else if (type.endsWith("GSA") && f.length > 2) {
            int mode = parseIntSafe(f[2], -1);
            if (mode >= 1 && mode <= 3) {
                synchronized (st) {
                    if ((nowMs - st.lastDumpLocMs) > 2500L && (nowMs - st.lastDirectLocMs) > 2500L) {
                        st.gpsFixStatus = (mode == 2) ? 2 : (mode == 3 ? 3 : 0);
                    }
                }
            }
        } else if (type.endsWith("RMC") && f.length > 8 && "A".equals(f[2])) {
            boolean needRmcLoc;
            int curFix;
            int curDr;
            synchronized (st) {
                needRmcLoc = (nowMs - st.lastDirectLocMs) > 1500L && (nowMs - st.lastDumpLocMs) > 1500L;
                curFix = st.gpsFixStatus > 0 ? st.gpsFixStatus : 3;
                curDr = st.gpsDrStatus;
            }
            if (!needRmcLoc) {
                return;
            }
            double lat = parseNmeaCoord(f[3], f[4]);
            double lon = parseNmeaCoord(f[5], f[6]);
            if (Double.isNaN(lat) || Double.isNaN(lon)) {
                return;
            }
            double knots = parseLeadingDouble(f[7], -1.0);
            float speedMps = knots >= 0.0 ? (float) (knots * 0.514444) : -1.0f;
            float trackDeg = (float) parseLeadingDouble(f[8], 0.0);
            if (f.length > 12 && "E".equals(f[12])) {
                curDr = 1;
            }
            applyLocationValues(st, lat, lon, trackDeg, trackDeg, speedMps,
                    0L, 0L, "nmea", nowMs, traceFile, curFix, curDr);
        }
    }

    public static long parseAndroidDurationMs(String etText) {
        if (etText == null || etText.isEmpty() || etText.contains("?")) {
            return 0L;
        }
        Matcher m = AndroidDurationPattern.matcher(etText);
        long totalMs = 0L;
        boolean matched = false;
        while (m.find()) {
            matched = true;
            long val = parseIntSafe(m.group(1), 0);
            String unit = m.group(2);
            if ("d".equals(unit)) totalMs += val * 86400000L;
            else if ("h".equals(unit)) totalMs += val * 3600000L;
            else if ("m".equals(unit)) totalMs += val * 60000L;
            else if ("s".equals(unit)) totalMs += val * 1000L;
            else if ("ms".equals(unit)) totalMs += val;
        }
        return matched ? totalMs : 0L;
    }

    private static int providerRank(String provider) {
        if ("gps".equals(provider)) return 3;
        if ("passive".equals(provider)) return 2;
        if ("network".equals(provider)) return 1;
        return 0;
    }

    public static boolean parseDumpsysLocation(
            String dumpText, NavState st, long sysElapsedNs, long nowMs, File traceFile) {
        if (dumpText == null || dumpText.isEmpty() || st == null) {
            return false;
        }
        String[] lines = dumpText.split("\\r?\\n");
        boolean inCoarse = false;
        int bestRank = -1;
        String bestProvider = null;
        double bestLat = 0.0;
        double bestLon = 0.0;
        float bestVel = -1.0f;
        float bestBear = 0.0f;
        float bestGnssHdg = 0.0f;
        long bestElapsedNs = 0L;
        int bestFix = 3;
        int bestDr = 0;
        int bestSat = -1;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.contains("Coarse") || line.startsWith("fudger:") || line.startsWith("Enabled Providers")) {
                inCoarse = true;
                continue;
            }
            if (line.startsWith("Last Known Locations:")) {
                inCoarse = false;
                continue;
            }
            if (inCoarse) {
                continue;
            }
            Matcher hm = DumpsysLocPattern.matcher(line);
            if (!hm.find()) {
                continue;
            }
            String provider = hm.group(1).toLowerCase(Locale.US);
            int rank = providerRank(provider);
            if (rank <= 0 || rank < bestRank) {
                continue;
            }
            double lat;
            double lon;
            try {
                lat = Double.parseDouble(hm.group(2));
                lon = Double.parseDouble(hm.group(3));
            } catch (NumberFormatException e) {
                continue;
            }
            if (Math.abs(lat) <= 0.1 || Math.abs(lat) > 90.0 || Math.abs(lon) <= 0.1 || Math.abs(lon) > 180.0) {
                continue;
            }
            String rest = hm.group(4);
            long etMs = 0L;
            Matcher etm = DumpsysEtPattern.matcher(rest);
            if (etm.find()) {
                etMs = parseAndroidDurationMs(etm.group(1));
            }
            long locElapsedNs = etMs * 1000000L;
            if (locElapsedNs > 0L && sysElapsedNs >= locElapsedNs && ((sysElapsedNs - locElapsedNs) / 1000000L) > 20000L) {
                continue;
            }

            float vel = (float) extractKeyDouble(rest, "\\bvel=([-+]?\\d+(?:\\.\\d+)?)", -1.0);
            if (vel < 0.0f) {
                vel = (float) extractKeyDouble(rest, "\\bgnssSpeed=([-+]?\\d+(?:\\.\\d+)?)", -1.0);
            }
            float bear = (float) extractKeyDouble(rest, "\\bbear=([-+]?\\d+(?:\\.\\d+)?)", 0.0);
            float gnssHdg = (float) extractKeyDouble(rest, "\\bgnssHeading=([-+]?\\d+(?:\\.\\d+)?)", 0.0);
            int gpsStatus = extractKeyInt(rest, "\\bgpsstatus\\s*=\\s*(-?\\d+)", 3);
            int rawDr = extractKeyInt(rest, "\\bdrstatus\\s*=\\s*(-?\\d+)", 0);
            int gyroS = extractKeyInt(rest, "\\bgyroS\\s*=\\s*(-?\\d+)", 0);
            int odoS = extractKeyInt(rest, "\\bodoS\\s*=\\s*(-?\\d+)", 0);
            int drStatus = (rawDr == 1 || (gyroS == 1 && odoS == 1)) ? 1 : 0;
            int sat = -1;
            Matcher sm = DumpsysSatPattern.matcher(rest);
            if (sm.find()) {
                sat = parseIntSafe(sm.group(1), -1);
            }

            bestRank = rank;
            bestProvider = provider;
            bestLat = lat;
            bestLon = lon;
            bestVel = vel;
            bestBear = bear;
            bestGnssHdg = gnssHdg;
            bestElapsedNs = locElapsedNs;
            bestFix = gpsStatus;
            bestDr = drStatus;
            bestSat = sat;
        }

        if (bestRank <= 0) {
            return false;
        }
        boolean applied = applyLocationValues(st, bestLat, bestLon, bestBear, bestGnssHdg, bestVel,
                bestElapsedNs, sysElapsedNs, bestProvider, nowMs, traceFile, bestFix, bestDr);
        if (applied) {
            synchronized (st) {
                st.lastDumpLocMs = nowMs;
                if (bestSat >= 0 && (nowMs - st.lastSatUpdateMs) > 2500L) {
                    st.gpsSatUsed = bestSat;
                    if (st.gpsSatInView < bestSat) {
                        st.gpsSatInView = bestSat;
                    }
                    st.lastSatUpdateMs = nowMs;
                }
            }
        }
        return applied;
    }

    private static double extractKeyDouble(String line, String regex, double def) {
        Matcher m = Pattern.compile(regex).matcher(line);
        if (m.find()) {
            return parseLeadingDouble(m.group(1), def);
        }
        return def;
    }

    private static long readSystemElapsedNs() {
        try {
            Class<?> clkCls = Class.forName("android.os.SystemClock");
            return ((Number) clkCls.getMethod("elapsedRealtimeNanos").invoke(null)).longValue();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static Object getILocationManager() {
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            Object binder = smCls.getMethod("getService", String.class).invoke(null, "location");
            if (binder == null) {
                return null;
            }
            Class<?> stubCls = Class.forName("android.location.ILocationManager$Stub");
            return stubCls.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureGpsStatusListenerRegistered(NavState st, File traceFile) {
        if (registeredGpsStatusBinder != null || st == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastGpsStatusRegAttemptMs < 5000L) {
            return;
        }
        lastGpsStatusRegAttemptMs = now;
        Object ilm = getILocationManager();
        if (ilm == null) {
            return;
        }
        try {
            Class<?> iGpsCls = Class.forName("android.location.IGpsStatusListener");
            Method addMethod = ilm.getClass().getMethod("addGpsStatusListener", iGpsCls, String.class);
            GpsStatusBinder listener = new GpsStatusBinder(st, traceFile);
            String[] pkgs = new String[]{"root", "android", "com.android.shell"};
            Throwable failure = null;
            for (String pkg : pkgs) {
                try {
                    Object ok = addMethod.invoke(ilm, listener, pkg);
                    if (Boolean.TRUE.equals(ok)) {
                        registeredGpsStatusBinder = listener;
                        System.out.println("[CarrotBridge] Registered IGpsStatusListener via ILocationManager (pkg=" + pkg + ")");
                        if (traceFile != null) {
                            appendTraceLine(traceFile, "GPS_STATUS_LISTENER_OK: pkg=" + pkg);
                        }
                        return;
                    }
                } catch (Throwable t) {
                    failure = t;
                }
            }
            if (failure != null) warnGpsStatusFailure(now, failure);
        } catch (Throwable t) {
            warnGpsStatusFailure(now, t);
        }
    }

    private static void warnGpsStatusFailure(long now, Throwable t) {
        if (now < lastGpsStatusWarningMs || now - lastGpsStatusWarningMs >= 60000L) {
            lastGpsStatusWarningMs = now;
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            System.out.println("[CarrotBridge] IGpsStatusListener registration failed: " + cause);
        }
    }

    private static int invokeOptionalIntMethod(Class<?> cls, Object obj, String methodName, int fallback) {
        try {
            Object v = cls.getMethod(methodName).invoke(obj);
            if (v instanceof Number) {
                return ((Number) v).intValue();
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static boolean extractAndApplyLocationObj(
            NavState st, Object loc, long sysElapsedNs, String provider, long nowMs, File traceFile) {
        if (loc == null) {
            return false;
        }
        try {
            Class<?> lc = loc.getClass();
            double lat = ((Number) lc.getMethod("getLatitude").invoke(loc)).doubleValue();
            double lon = ((Number) lc.getMethod("getLongitude").invoke(loc)).doubleValue();
            float bearing = ((Number) lc.getMethod("getBearing").invoke(loc)).floatValue();
            float gnssHdg = 0.0f;
            try {
                gnssHdg = ((Number) lc.getMethod("getGnssHeading").invoke(loc)).floatValue();
            } catch (Throwable ignored) {
            }
            float speed = -1.0f;
            try {
                boolean hasSpd = ((Boolean) lc.getMethod("hasSpeed").invoke(loc)).booleanValue();
                if (hasSpd) {
                    speed = ((Number) lc.getMethod("getSpeed").invoke(loc)).floatValue();
                }
            } catch (Throwable ignored) {
            }
            long locElapsedNs = 0L;
            try {
                locElapsedNs = ((Number) lc.getMethod("getElapsedRealtimeNanos").invoke(loc)).longValue();
            } catch (Throwable ignored) {
            }
            int sat = -1;
            try {
                Object extras = lc.getMethod("getExtras").invoke(loc);
                if (extras != null) {
                    sat = ((Number) extras.getClass().getMethod("getInt", String.class, int.class)
                            .invoke(extras, "satellites", Integer.valueOf(-1))).intValue();
                }
            } catch (Throwable ignored) {
            }
            int gpsStatus = invokeOptionalIntMethod(lc, loc, "getGpsstatus", 3);
            int rawDr = invokeOptionalIntMethod(lc, loc, "getDrStatus", 0);
            int gyro = invokeOptionalIntMethod(lc, loc, "getGyrostatus", 0);
            int odo = invokeOptionalIntMethod(lc, loc, "getOdostatus", 0);
            int drStatus = (rawDr == 1 || (gyro == 1 && odo == 1)) ? 1 : 0;
            boolean ok = applyLocationValues(st, lat, lon, bearing, gnssHdg, speed, locElapsedNs, sysElapsedNs,
                    provider, nowMs, traceFile, gpsStatus, drStatus);
            if (ok) {
                synchronized (st) {
                    st.lastDirectLocMs = nowMs;
                    if (sat >= 0 && (nowMs - st.lastSatUpdateMs) > 2500L) {
                        st.gpsSatUsed = sat;
                        if (st.gpsSatInView < sat) {
                            st.gpsSatInView = sat;
                        }
                        st.lastSatUpdateMs = nowMs;
                    }
                }
            }
            return ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void pollAndroidLocationManager(NavState st, File traceFile) {
        ensureGpsStatusListenerRegistered(st, traceFile);
        long nowMs = System.currentTimeMillis();
        long sysElapsedNs = readSystemElapsedNs();

        String[] providers = new String[]{"gps", "passive", "network"};
        Object sysCtx = StatusDashboardOverlay.getSysContext();
        Object lm = null;
        Method lmGetLastKnown = null;
        if (sysCtx != null) {
            try {
                lm = sysCtx.getClass().getMethod("getSystemService", String.class).invoke(sysCtx, "location");
                if (lm != null) {
                    lmGetLastKnown = lm.getClass().getMethod("getLastKnownLocation", String.class);
                }
            } catch (Throwable ignored) {
                lm = null;
            }
        }

        Object ilm = null;
        Method ilmGetLastLoc = null;
        Class<?> lrCls = null;
        Method lrCreate = null;

        for (String provider : providers) {
            Object loc = null;
            if (lm != null && lmGetLastKnown != null) {
                try {
                    loc = lmGetLastKnown.invoke(lm, provider);
                } catch (Throwable ignored) {
                }
            }
            if (loc == null) {
                try {
                    if (ilm == null) {
                        ilm = getILocationManager();
                        if (ilm != null) {
                            lrCls = Class.forName("android.location.LocationRequest");
                            lrCreate = lrCls.getMethod("createFromDeprecatedProvider",
                                    String.class, long.class, float.class, boolean.class);
                            ilmGetLastLoc = ilm.getClass().getMethod("getLastLocation", lrCls, String.class);
                        }
                    }
                    if (ilm != null && lrCreate != null && ilmGetLastLoc != null) {
                        Object req = lrCreate.invoke(null, provider, Long.valueOf(0L), Float.valueOf(0.0f), Boolean.TRUE);
                        loc = ilmGetLastLoc.invoke(ilm, req, "android");
                    }
                } catch (Throwable ignored) {
                }
            }
            if (extractAndApplyLocationObj(st, loc, sysElapsedNs, provider, nowMs, traceFile)) {
                return;
            }
        }
    }

    private static boolean parseMnsoftClusterLogLocked(String line, NavState st, long nowMs) {
        if (line.contains("[IL TBT Info - 0x4E] DisplayType =")) {
            String val = substringAfter(line, "DisplayType =").trim();
            applyDisplayTypeStringLocked(st, val);
        } else if (line.contains("[IL TBT Info - 0x4E] Direction =")) {
            String val = substringAfter(line, "Direction =").trim();
            double deg = parseLeadingDouble(val, -1.0);
            st.tbtDirectionDeg = (deg >= 0.0 && deg <= 360.0) ? deg : -1.0;
        } else if (line.contains("[IL TBT Info - 0x4E] Distance =")) {
            String val = substringAfter(line, "Distance =").trim();
            st.tbtDistM = parseDistanceWithUnitText(val);
        } else if (line.contains("[IL TBT Info - 0x4E] BarGraphLevel =")) {
            String val = substringAfter(line, "BarGraphLevel =").trim();
            if (val.contains("Not") || val.contains("Invalid")) {
                st.tbtBarGraph = -1;
            } else {
                st.tbtBarGraph = (int) parseLeadingDouble(val.replace("%", ""), -1);
            }
        } else if (line.contains("sendCluster_H_U_Navi_T_TurnName() UTF-16LI =")) {
            String raw = substringAfter(line, "UTF-16LI =").trim();
            String cleaned = cleanDecodedString(raw);
            st.crossroadName = cleaned;
        } else if (line.contains("[TP Crossroad Name - 0x4F(0xF0)] Crossroad Name =")) {
            String raw = substringAfter(line, "Crossroad Name =").trim();
            if (raw.isEmpty()) {
                st.crossroadName = "";
            } else {
                String decoded = decodeMnsoftTpString(raw);
                if (!decoded.isEmpty() && (!decoded.contains("\uFFFD") || st.crossroadName.isEmpty())) {
                    st.crossroadName = decoded;
                }
            }
        } else if (line.contains("[IL TBT Sub Info - 0x4D] Distance To Destination =")) {
            String val = substringAfter(line, "Distance To Destination =").trim();
            if (val.contains("Invalid") || val.contains("None")) {
                st.remainDistM = 0;
                st.remainTimeSec = 0;
                st.lastLogcatSubInfoMs = 0L;
            } else {
                int d = parseDistanceWithUnitText(val);
                if (d >= 0) {
                    st.remainDistM = d;
                    st.lastLogcatSubInfoMs = nowMs;
                }
            }
        } else if (line.contains("[IL TBT Sub Info - 0x4D] TimeType =")) {
            String val = substringAfter(line, "TimeType =").trim();
            int tt = parseIntSafe(val, -1);
            if (tt >= 0) st.subInfoTimeType = tt;
        } else if (line.contains("[IL TBT Sub Info - 0x4D] Time =")) {
            String val = substringAfter(line, "Time =").trim();
            int colon = val.indexOf(':');
            if (colon > 0) {
                int hh = parseIntSafe(val.substring(0, colon).trim(), -1);
                int mm = parseIntSafe(val.substring(colon + 1).trim(), -1);
                applySubInfoTimeLocked(st, st.subInfoTimeType, hh, mm);
            }
        } else if (line.contains("[IL TBT Sub Info - 0x4D] Compass =")) {
            String val = substringAfter(line, "Compass =").trim();
            double deg = parseLeadingDouble(val, -1.0);
            if (deg >= 0.0 && deg <= 360.0) st.headingDeg = normalizeHeadingDeg(deg);
        } else if (line.contains("[IL TBT Sub Info 2 - 0x4C] Distance To Next Point 1 =")) {
            String val = substringAfter(line, "Distance To Next Point 1 =").trim();
            st.subInfo2Dist1M = parseDistanceWithUnitText(val);
            st.lastLogcatSubInfo2Ms = nowMs;
        } else if (line.contains("[IL TBT Sub Info 2 - 0x4C] Distance To Next Point 2 =")) {
            String val = substringAfter(line, "Distance To Next Point 2 =").trim();
            st.subInfo2Dist2M = parseDistanceWithUnitText(val);
            st.lastLogcatSubInfo2Ms = nowMs;
        } else if (line.contains("[SEGInfo] tunnel =")) {
            st.inTunnel = parseIntSafe(substringAfter(line, "tunnel =").trim(), 0) == 1;
        } else if (line.contains("[POSInfo] RangeSpeed =")) {
            int rawAvg = parseIntSafe(substringAfter(line, "RangeSpeed =").trim(), 0);
            st.stdPosRangeAvgSpeed = (rawAvg <= 0 || rawAvg >= 255) ? 0 : rawAvg;
        } else if (line.contains("[IL TBT CamDistance - 0x4F] overDec :")) {
            int over = parseIntSafe(substringAfter(line, "overDec :").trim(), 65535);
            st.cam4fOverDec = over;
            if (over < 0 || over >= 65535) {
                st.camWarnDistM = 0;
            } else {
                int scale = (st.cam4fScale >= 0 && st.cam4fScale < 15) ? st.cam4fScale : 0;
                int under = (st.cam4fUnderDec >= 0 && st.cam4fUnderDec < 10) ? st.cam4fUnderDec : 0;
                st.camWarnDistM = convertDistToMeters(over, under, scale, false);
                st.lastCamWarnDistMs = System.currentTimeMillis();
            }
        } else if (line.contains("[IL TBT CamDistance - 0x4F] underDec :")) {
            st.cam4fUnderDec = parseIntSafe(substringAfter(line, "underDec :").trim(), 0);
        } else if (line.contains("[IL TBT CamDistance - 0x4F] scale :")) {
            st.cam4fScale = parseIntSafe(substringAfter(line, "scale :").trim(), 15);
            if (st.cam4fOverDec < 0 || st.cam4fOverDec >= 65535 || st.cam4fScale < 0 || st.cam4fScale >= 15) {
                st.camWarnDistM = 0;
            } else {
                int under = (st.cam4fUnderDec >= 0 && st.cam4fUnderDec < 10) ? st.cam4fUnderDec : 0;
                st.camWarnDistM = convertDistToMeters(st.cam4fOverDec, under, st.cam4fScale, false);
                st.lastCamWarnDistMs = System.currentTimeMillis();
            }
        } else if (line.contains("[IL TBT Trap Info - 0x4B] speed Limit(int) =")) {
            int spd = normalizeTrapSpeed(parseIntSafe(substringAfter(line, "speed Limit(int) =").trim(), 0));
            st.trapSpeedLimit = spd;
            if (spd > 0) {
                st.sectionLatchedSpeed = spd;
                st.lastTrapSpeedMs = System.currentTimeMillis();
                refreshRoadLimitLocked(st);
            }
        } else if (line.contains("[IL TBT Trap Info - 0x4B] speed info type(int) =")) {
            int sit = parseIntSafe(substringAfter(line, "speed info type(int) =").trim(), 0);
            st.speedInfoType = (sit < 0 || sit >= 15) ? 0 : sit;
        } else if (line.contains("[IL TBT Trap Info - 0x4B] FixedSpeed =")) {
            String val = substringAfter(line, "FixedSpeed =").trim();
            st.fixedSpeed = (val.contains("None") || val.contains("Invalid")) ? 0 : normalizeTrapSpeed(parseIntSafe(val, 0));
            if (st.fixedSpeed > 0) {
                st.sectionLatchedSpeed = st.fixedSpeed;
                st.lastTrapSpeedMs = System.currentTimeMillis();
                refreshRoadLimitLocked(st);
            }
        } else if (line.contains("[IL TBT Trap Info - 0x4B] MobileSpeed =")) {
            String val = substringAfter(line, "MobileSpeed =").trim();
            st.mobileSpeed = (val.contains("None") || val.contains("Invalid")) ? 0 : normalizeTrapSpeed(parseIntSafe(val, 0));
        } else if (line.contains("[IL TBT Trap Info - 0x4B] SpeedRedLight =")) {
            String val = substringAfter(line, "SpeedRedLight =").trim();
            st.redlineSpeed = (val.contains("None") || val.contains("Invalid")) ? 0 : normalizeTrapSpeed(parseIntSafe(val, 0));
            if (st.redlineSpeed > 0) refreshRoadLimitLocked(st);
        } else {
            return false;
        }
        return true;
    }

    private static void updatePopupDistLocked(NavState st) {
        if (st.warnPopupInfo <= 0 || st.warnPopupOverDec < 0 || st.warnPopupOverDec >= 65535
                || st.warnPopupScale < 0 || st.warnPopupScale >= 15) {
            st.camPopupDistM = 0;
        } else {
            int under = (st.warnPopupUnderDec >= 0 && st.warnPopupUnderDec < 10) ? st.warnPopupUnderDec : 0;
            st.camPopupDistM = convertDistToMeters(st.warnPopupOverDec, under, st.warnPopupScale, false);
        }
    }

    // =========================================================================
    // PARSER: DUMPSYS (dumpsys activity service com.hkmc.micom.ClusterService)
    // =========================================================================

    /**
     * Parses ClusterService dumpsys TBT SubInfo remaining distance, repairing HKMC firmware bug where
     * km values (e.g. "6.1 METER" or "6.0 METER" when 1st turn is 400m) are emitted with the "METER" label.
     */
    public static int parseDumpsysSubInfoDistMeters(String distText, int currentTbtDistM) {
        if (distText == null || distText.isEmpty()) {
            return -1;
        }
        String u = distText.trim().toUpperCase(Locale.US);
        if (u.contains("INVALID") || u.contains("NONE")) {
            return 0;
        }
        if (u.contains("KILO") || u.contains("KM")) {
            return parseDistanceWithUnitText(distText);
        }
        double val = parseLeadingDouble(distText, -1.0);
        if (val < 0.0) {
            return -1;
        }
        boolean hasFraction = Math.abs(val - Math.rint(val)) > 0.01;
        boolean smallerThanTurn = (val >= 1.0 && val < 500.0
                && currentTbtDistM > (int) Math.round(val) + 20
                && val * 1000.0 >= currentTbtDistM);
        if (hasFraction || smallerThanTurn) {
            return (int) Math.round(val * 1000.0);
        }
        return (int) Math.round(val);
    }

    public static void parseDumpsysCluster(String dumpText, NavState st) {
        parseDumpsysCluster(dumpText, st, System.currentTimeMillis());
    }

    public static void parseDumpsysCluster(String dumpText, NavState st, long nowMs) {
        if (dumpText == null || dumpText.isEmpty()) return;
        String section = "";
        String[] lines = dumpText.split("\n");

        synchronized (st) {
            st.lastUpdateMs = nowMs;
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;

                if (line.startsWith("TBT Trap Info:")) {
                    section = "TRAP";
                    continue;
                } else if (line.startsWith("TBT Info:")) {
                    section = "TBT";
                    continue;
                } else if (line.startsWith("TBT SubInfo:")) {
                    section = "SUB1";
                    continue;
                } else if (line.startsWith("TBT SubInfo2:")) {
                    section = "SUB2";
                    continue;
                } else if (line.startsWith("STD POS P Info:")) {
                    section = "STDPOS";
                    continue;
                } else if (line.startsWith("STD SEG E Info:")) {
                    section = "STDSEG";
                    continue;
                } else if (line.startsWith("SCC HU P Info:")) {
                    section = "SCC";
                    continue;
                } else if (line.startsWith("OperationStatus")) {
                    section = "ROOT";
                }

                if ("TRAP".equals(section)) {
                    if (line.contains("Mobile") && line.contains("Speed")) {
                        st.mobileSpeed = normalizeTrapSpeed(extractKeyInt(line, "Mobile\\s+Speed\\s*=\\s*(-?\\d+)", st.mobileSpeed));
                    }
                    if (line.contains("Fixed") && line.contains("Speed")) {
                        st.fixedSpeed = normalizeTrapSpeed(extractKeyInt(line, "Fixed\\s+Speed\\s*=\\s*(-?\\d+)", st.fixedSpeed));
                        if (st.fixedSpeed > 0) {
                            st.sectionLatchedSpeed = st.fixedSpeed;
                            st.lastTrapSpeedMs = System.currentTimeMillis();
                        }
                    }
                    if (line.contains("Redline") && line.contains("Speed")) {
                        st.redlineSpeed = normalizeTrapSpeed(extractKeyInt(line, "Redline\\s+Speed\\s*=\\s*(-?\\d+)", st.redlineSpeed));
                    }
                    if (line.contains("SpeedLimit") && !line.contains("Type") && !line.contains("Unit")) {
                        st.trapSpeedLimit = normalizeTrapSpeed(extractKeyInt(line, "SpeedLimit\\s*=\\s*(-?\\d+)", st.trapSpeedLimit));
                        if (st.trapSpeedLimit > 0) {
                            st.sectionLatchedSpeed = st.trapSpeedLimit;
                            st.lastTrapSpeedMs = System.currentTimeMillis();
                        }
                    }
                    if (line.contains("SpeedInfoType")) {
                        int sit = extractKeyInt(line, "SpeedInfoType\\s*=\\s*(-?\\d+)", st.speedInfoType);
                        st.speedInfoType = (sit < 0 || sit >= 15) ? 0 : sit;
                    }
                    if (line.contains("CameraSafetyAlert")) {
                        int csa = extractKeyInt(line, "CameraSafetyAlert\\s*=\\s*(-?\\d+)", st.cameraSafetyAlert);
                        st.cameraSafetyAlert = (csa < 0 || csa >= 15) ? 0 : csa;
                    }
                    if (line.contains("OverspeedAlarm")) {
                        st.overSpeedAlarm = extractKeyInt(line, "OverspeedAlarm\\s*=\\s*(-?\\d+)", st.overSpeedAlarm);
                    }
                    if (line.startsWith("Warning Zone")) {
                        String wz = substringAfter(line, "=").trim();
                        if (wz.contains("SCHOOL ZONE")) st.warningZone = 2;
                        else if (wz.contains("SPEED BUMP")) st.warningZone = 8;
                        else if (wz.contains("NONE") || wz.equals("0")) st.warningZone = 0;
                    }
                    if (line.startsWith("NonSpeed Trap")) {
                        String ns = substringAfter(line, "=").trim();
                        if (ns.contains("PLATE RECOGN")) st.nonSpeed = 7;
                        else if (ns.contains("RED LIGHT")) st.nonSpeed = 1;
                        else if (ns.contains("BUS ONLY")) st.nonSpeed = 2;
                    }
                    if (line.startsWith("BarGraphLevel")) {
                        // Note: firmware bug appends TollgateUnit (e.g. "0 OFF" or "62 KRW")
                        String bg = substringAfter(line, "=").trim();
                        st.trapBarGraph = (int) parseLeadingDouble(bg, st.trapBarGraph);
                    }
                } else if ("TBT".equals(section)) {
                    if (line.startsWith("Display Type")) {
                        String dt = substringAfter(line, "=").trim();
                        applyDisplayTypeStringLocked(st, dt);
                    } else if (line.startsWith("Direction")) {
                        String dir = substringAfter(line, "=").trim();
                        double deg = parseLeadingDouble(dir, -1.0);
                        st.tbtDirectionDeg = (deg >= 0.0 && deg <= 360.0) ? deg : -1.0;
                    } else if (line.startsWith("Distance")) {
                        String dist = substringAfter(line, "=").trim();
                        st.tbtDistM = parseDistanceWithUnitText(dist);
                    } else if (line.startsWith("BarGraph Level")) {
                        String bg = substringAfter(line, "=").trim();
                        if (bg.contains("None") || bg.contains("Not") || bg.contains("Invalid")) {
                            st.tbtBarGraph = -1;
                        } else {
                            st.tbtBarGraph = (int) parseLeadingDouble(bg, -1);
                        }
                    }
                } else if ("SUB1".equals(section)) {
                    boolean logcatSub1Fresh = st.lastLogcatSubInfoMs > 0L
                            && nowMs >= st.lastLogcatSubInfoMs
                            && (nowMs - st.lastLogcatSubInfoMs) <= 5000L;
                    if (line.startsWith("time type")) {
                        int tt = extractKeyInt(line, "time\\s+type\\s*=\\s*(-?\\d+)", -1);
                        if (tt == 1 || tt == 2) st.subInfoTimeType = tt;
                        else if (tt >= 3) st.subInfoTimeType = 0;
                    }
                    if (line.startsWith("distance")) {
                        String[] parts = line.split("\\|");
                        if (parts.length > 1 && parts[1].contains("time")) {
                            String ttStr = substringAfter(parts[1], "=").trim().toUpperCase(Locale.US);
                            if (ttStr.contains("ESTIMATE") || ttStr.contains("ARRIVAL")) st.subInfoTimeType = 1;
                            else if (ttStr.contains("NECESSARY")) st.subInfoTimeType = 2;
                            else if (ttStr.contains("NONE") || ttStr.contains("INVALID")) st.subInfoTimeType = 0;
                        }
                        if (!logcatSub1Fresh) {
                            String d = substringAfter(parts[0], "=").trim();
                            int distM = parseDumpsysSubInfoDistMeters(d, st.tbtDistM);
                            if (distM >= 0) st.remainDistM = distM;
                        }
                    }
                    if (line.contains("minutes") && !logcatSub1Fresh) {
                        int hrs = extractKeyInt(line, "hours\\s*=\\s*(-?\\d+)", -1);
                        int mins = extractKeyInt(line, "minutes\\s*=\\s*(-?\\d+)", -1);
                        if (hrs >= 0 && mins >= 0 && mins < 60) {
                            applySubInfoTimeLocked(st, st.subInfoTimeType > 0 ? st.subInfoTimeType : 2, hrs, mins);
                        } else if (mins >= 0 && mins < 255 && st.subInfoTimeType != 1) {
                            st.remainTimeSec = mins * 60;
                        }
                    }
                    if (line.startsWith("CompassDegree")) {
                        double deg = parseLeadingDouble(substringAfter(line, "=").trim(), -1.0);
                        if (deg >= 0.0 && deg <= 360.0 && !isGpsFresh(st, nowMs)) {
                            st.headingDeg = normalizeHeadingDeg(deg);
                        }
                    }
                } else if ("SUB2".equals(section)) {
                    boolean logcatSub2Fresh = st.lastLogcatSubInfo2Ms > 0L
                            && nowMs >= st.lastLogcatSubInfo2Ms
                            && (nowMs - st.lastLogcatSubInfo2Ms) <= 5000L;
                    if (line.startsWith("next 1")) {
                        int d1 = parseDistanceWithUnitText(substringAfter(line, "=").trim());
                        if (!logcatSub2Fresh || d1 > 0) {
                            st.subInfo2Dist1M = d1;
                        }
                    } else if (line.startsWith("next 2")) {
                        int d2 = parseDistanceWithUnitText(substringAfter(line, "=").trim());
                        if (!logcatSub2Fresh || d2 > 0) {
                            st.subInfo2Dist2M = d2;
                        }
                    }
                } else if ("STDPOS".equals(section)) {
                    if (line.contains("RangeAvgSpeed")) {
                        int rawAvg = extractKeyInt(line, "RangeAvgSpeed\\s*=\\s*(-?\\d+)", st.stdPosRangeAvgSpeed);
                        st.stdPosRangeAvgSpeed = (rawAvg <= 0 || rawAvg >= 255) ? 0 : rawAvg;
                    }
                } else if ("STDSEG".equals(section)) {
                    if (line.startsWith("Tunnel")) {
                        st.inTunnel = extractKeyInt(line, "Tunnel\\s*=\\s*(-?\\d+)", 0) == 1;
                    }
                } else if ("SCC".equals(section)) {
                    if (line.contains("RangeCamInfo")) {
                        int ri = extractKeyInt(line, "RangeCamInfo\\s*=\\s*(-?\\d+)", st.rangeCamInfo);
                        st.rangeCamInfo = (ri < 0 || ri >= 7) ? 0 : ri;
                    }
                    if (line.contains("RangeCamDist")) {
                        int rd = extractKeyInt(line, "RangeCamDist\\s*=\\s*(-?\\d+)", st.rangeCamDist);
                        st.rangeCamDist = (rd < 0 || rd >= 65535) ? 0 : rd;
                    }
                    if (line.contains("RangeCamSpdLimit")) {
                        int rs = extractKeyInt(line, "RangeCamSpdLimit\\s*=\\s*(-?\\d+)", st.rangeCamSpdLimit);
                        st.rangeCamSpdLimit = (rs == 15) ? 0 : normalizeTrapSpeed(rs);
                        if (st.rangeCamSpdLimit > 0) {
                            st.sectionLatchedSpeed = st.rangeCamSpdLimit;
                            st.lastTrapSpeedMs = System.currentTimeMillis();
                        }
                    }
                    if (line.contains("RangeCamAvgMovingSpd")) {
                        int rawAvg = extractKeyInt(line, "RangeCamAvgMovingSpd\\s*=\\s*(-?\\d+)", st.rangeCamAvgMovingSpd);
                        st.rangeCamAvgMovingSpd = (rawAvg <= 0 || rawAvg >= 255) ? 0 : rawAvg;
                    }
                    if (line.contains("SetDestStatus")) {
                        st.setDestStatus = extractKeyInt(line, "SetDestStatus\\s*=\\s*(-?\\d+)", st.setDestStatus);
                    }
                    if (line.contains("OffRouteStatus")) {
                        st.offRouteStatus = normalizeOffRouteStatus(
                                extractKeyInt(line, "OffRouteStatus\\s*=\\s*(-?\\d+)", st.offRouteStatus));
                    }
                }

                // Root TP fields
                if (line.startsWith("OperationStatus")) {
                    st.operationStatus = extractKeyInt(line, "OperationStatus\\s*=\\s*(-?\\d+)", st.operationStatus);
                } else if (line.startsWith("CrossName =")) {
                    String hex = substringAfter(line, "CrossName =").trim();
                    String decoded = decodeTpHexCrossName(hex);
                    if (!decoded.isEmpty()) st.crossroadName = decoded;
                } else if (line.startsWith("DestName =")) {
                    String hex = substringAfter(line, "DestName =").trim();
                    String decoded = decodeTpHexDestName(hex);
                    if (!decoded.isEmpty()) st.destName = decoded;
                } else if (line.startsWith("TurnList =")) {
                    String hex = substringAfter(line, "TurnList =").trim();
                    decodeTpHexTurnListLocked(hex, st);
                }
            }
            refreshRoadLimitLocked(st);
        }
    }

    // =========================================================================
    // MAPPING ENGINE: NavState -> CarrotPacket (CarrotServ.update 7706 format)
    // =========================================================================

    /**
     * Normalizes heading into [0.0, 360.0) at 0.1-deg precision so "%.1f" formatting
     * never outputs "360.0" (rejected by carrot-wip GPSSources: 0 <= heading < 360).
     */
    public static double normalizeHeadingDeg(double deg) {
        if (Double.isNaN(deg) || Double.isInfinite(deg) || deg < 0.0 || deg > 360.0) {
            return 0.0;
        }
        double norm = deg % 360.0;
        double rounded1 = Math.round(norm * 10.0) / 10.0;
        if (rounded1 < 0.0 || rounded1 >= 360.0) {
            return 0.0;
        }
        return rounded1;
    }

    public static boolean isGpsFresh(NavState st, long nowMs) {
        return st != null
                && st.lat != 0.0 && st.lon != 0.0
                && st.lastGpsFixMs > 0L
                && nowMs >= st.lastGpsFixMs
                && (nowMs - st.lastGpsFixMs) <= GPS_STALE_TIMEOUT_MS;
    }

    private static boolean isSpeedBumpWarningCode(int code) {
        return code == 8 || code == 15 || code == 128 || code == -128;
    }

    private static void resetSpeedBumpTrackerLocked(NavState st) {
        st.bumpActive = false;
        st.bumpHadLiveDist = false;
        st.lastBumpLiveDistM = 0;
        st.bumpEstDistM = 0.0;
        st.lastBumpTickMs = 0L;
    }

    private static int resolveSpeedBumpDistLocked(NavState st, int liveWarnDistM, long nowMs) {
        double dtSec = (st.bumpActive && st.lastBumpTickMs > 0L && nowMs > st.lastBumpTickMs)
                ? Math.min(2.0, (nowMs - st.lastBumpTickMs) / 1000.0)
                : 0.0;
        double speedMps = (st.posSpeedKph > 0.5 && st.posSpeedKph < 300.0)
                ? (st.posSpeedKph / 3.6)
                : 0.0;
        double deltaM = speedMps * dtSec;

        if (liveWarnDistM > 0) {
            if (!st.bumpActive || liveWarnDistM != st.lastBumpLiveDistM) {
                st.bumpEstDistM = liveWarnDistM;
                st.lastBumpLiveDistM = liveWarnDistM;
            } else if (deltaM > 0.0) {
                double stepFloor = Math.max(BUMP_HOLD_DIST_M, liveWarnDistM - 9);
                st.bumpEstDistM = Math.max(stepFloor, st.bumpEstDistM - deltaM);
            }
            st.bumpHadLiveDist = true;
        } else {
            if (!st.bumpActive) {
                st.bumpEstDistM = bumpFallbackStartDistM;
                st.lastBumpLiveDistM = 0;
            } else {
                st.lastBumpLiveDistM = 0;
                if (deltaM > 0.0) {
                    st.bumpEstDistM = Math.max(BUMP_HOLD_DIST_M, st.bumpEstDistM - deltaM);
                } else if (st.bumpHadLiveDist && st.bumpEstDistM < BUMP_HOLD_DIST_M) {
                    st.bumpEstDistM = BUMP_HOLD_DIST_M;
                }
            }
        }

        st.bumpActive = true;
        st.lastBumpTickMs = nowMs;
        return Math.max(BUMP_HOLD_DIST_M, (int) Math.round(st.bumpEstDistM));
    }

    private static void resetSectionTrackerLocked(NavState st) {
        st.sectionInsideActive = false;
        st.sectionIntegrDistM = 0.0;
        st.sectionIntegrTimeSec = 0.0;
        st.lastSectionTickMs = 0L;
        st.sectionAvgReleased = false;
        st.sectionAvgIsEstimated = false;
    }

    private static int resolveSectionAvgSpeedLocked(NavState st, int oemAvgSpd,
                                                    boolean isInsideSection, long nowMs) {
        if (!isInsideSection) {
            resetSectionTrackerLocked(st);
            return 0;
        }
        if (st.sectionInsideActive && st.lastSectionTickMs > 0L && nowMs > st.lastSectionTickMs) {
            double dtSec = Math.min(2.0, (nowMs - st.lastSectionTickMs) / 1000.0);
            double spdKph = (st.posSpeedKph >= 0.0 && st.posSpeedKph < 300.0) ? st.posSpeedKph : 0.0;
            st.sectionIntegrTimeSec += dtSec;
            if (spdKph > 0.5) {
                st.sectionIntegrDistM += (spdKph / 3.6) * dtSec;
            }
        }
        st.sectionInsideActive = true;
        st.lastSectionTickMs = nowMs;
        if (oemAvgSpd > 0) {
            st.sectionAvgIsEstimated = false;
            return oemAvgSpd;
        }
        if (st.sectionIntegrTimeSec >= SECTION_CALC_MIN_TIME_SEC
                && st.sectionIntegrDistM >= SECTION_CALC_MIN_DIST_M) {
            int calcSpd = (int) Math.round((st.sectionIntegrDistM / st.sectionIntegrTimeSec) * 3.6);
            if (calcSpd > 0 && calcSpd < 255) {
                st.sectionAvgIsEstimated = true;
                return calcSpd;
            }
        }
        st.sectionAvgIsEstimated = false;
        return 0;
    }

    private static boolean updateSectionAvgReleaseLocked(NavState st, boolean isStartApproach,
                                                         boolean hasKnownSecDist, int secLimit,
                                                         int effectiveAvgSpd) {
        if (!sectionAvgControlEnabled || isStartApproach || !hasKnownSecDist
                || secLimit < 30 || effectiveAvgSpd <= 0) {
            st.sectionAvgReleased = false;
            return false;
        }
        if (st.sectionAvgReleased) {
            if (effectiveAvgSpd >= secLimit - SECTION_AVG_ENGAGE_MARGIN_KPH) {
                st.sectionAvgReleased = false;
            }
        } else {
            if (effectiveAvgSpd <= secLimit - SECTION_AVG_RELEASE_MARGIN_KPH) {
                st.sectionAvgReleased = true;
            }
        }
        return st.sectionAvgReleased;
    }

    public static CarrotPacket buildCarrotPacket(NavState st) {
        return buildCarrotPacket(st, System.currentTimeMillis());
    }

    public static CarrotPacket buildCarrotPacket(NavState st, long nowMs) {
        CarrotPacket pkt = new CarrotPacket();
        synchronized (st) {
            st.carrotIndex++;
            pkt.carrotIndex = st.carrotIndex;
            pkt.epochTime = nowMs / 1000L;
            pkt.nRoadLimitSpeed = st.nRoadLimitSpeed > 0 ? st.nRoadLimitSpeed : 30;
            pkt.roadcate = st.roadcate;

            // 1. Determine camera distance (prefer updateNaviWarnDist warnDistOverDec/overDec, fallback to nextCamDist)
            // Note: trapBarGraph (barGraphLevel in updateTBTTrapInfo) is TBT_BarGraph100Level for turns, NOT camera distance.
            int camDist = st.camWarnDistM;
            if (camDist <= 0 && st.nextCamDist > 0 && st.nextCamDist < 1023) {
                camDist = st.nextCamDist;
            }

            int gen5wCamLimit = st.trapSpeedLimit > 0 ? st.trapSpeedLimit
                    : (st.slifSpeedLimit > 0 ? st.slifSpeedLimit : pkt.nRoadLimitSpeed);
            boolean isSchoolZone = (st.warningZone == 2 || st.warningZone2 == 2);
            boolean isSpeedBump = isSpeedBumpWarningCode(st.warningZone) || isSpeedBumpWarningCode(st.warningZone2);
            if (!isSpeedBump) {
                resetSpeedBumpTrackerLocked(st);
            }

            int avgSpd = (st.rangeCamAvgMovingSpd > 0 && st.rangeCamAvgMovingSpd < 255)
                    ? st.rangeCamAvgMovingSpd
                    : ((st.stdPosRangeAvgSpeed > 0 && st.stdPosRangeAvgSpeed < 255) ? st.stdPosRangeAvgSpeed : 0);

            if (st.rangeCamSpdLimit > 0) {
                st.sectionLatchedSpeed = st.rangeCamSpdLimit;
                st.lastTrapSpeedMs = nowMs;
            } else if (st.fixedSpeed > 0) {
                st.sectionLatchedSpeed = st.fixedSpeed;
                st.lastTrapSpeedMs = nowMs;
            } else if (st.trapSpeedLimit > 0) {
                st.sectionLatchedSpeed = st.trapSpeedLimit;
                st.lastTrapSpeedMs = nowMs;
            }

            // Section speed enforcement (구간단속) is active across all 3 phases:
            //   1) Approaching start point: speedInfoType==4 / cameraSafetyAlert==4 / rangeCamInfo>0 / warnPopupInfo>0
            //   2) Driving inside section zone: avgSpd>0 ([POSInfo] RangeSpeed / rangeAvgSpeed) or warnPopupInfo>0 (popupDist)
            //   3) Approaching end point: avgSpd>0 or warnPopupInfo>0 or speedInfoType==4 / cameraSafetyAlert==4
            boolean isSectionActive = (st.rangeCamInfo > 0 && st.rangeCamInfo < 7 && ((st.rangeCamDist > 0 && st.rangeCamDist < 65535) || avgSpd > 0))
                    || (avgSpd > 0)
                    || (st.warnPopupInfo > 0 && st.camPopupDistM > 0)
                    || (st.speedInfoType == 4 || st.cameraSafetyAlert == 4);
            boolean isRearCamera = (st.nonSpeed == 7 || st.nonSpeed == 64 || st.nonSpeed == 31);
            boolean isStartApproach = (st.speedInfoType == 4 || st.cameraSafetyAlert == 4);

            if (isSectionActive) {
                st.lastTrapSpeedMs = nowMs;
            } else {
                resetSectionTrackerLocked(st);
                if (st.fixedSpeed <= 0 && st.trapSpeedLimit <= 0 && st.rangeCamSpdLimit <= 0
                        && (nowMs - st.lastTrapSpeedMs > 15000L)) {
                    st.sectionLatchedSpeed = 0;
                }
            }

            // 2. Primary SDI mapping (7 items, supporting both legacy fixedSpeed/redlineSpeed/mobileSpeed and Gen5W speedInfoType/cameraSafetyAlert/speedLimit)
            if (isSectionActive) {
                // Item 4 & 5: Section speed enforcement + average vehicle speed
                int secLimit = st.rangeCamSpdLimit > 0 ? st.rangeCamSpdLimit
                        : (st.fixedSpeed > 0 ? st.fixedSpeed
                        : (st.trapSpeedLimit > 0 ? st.trapSpeedLimit
                        : (st.sectionLatchedSpeed > 0 ? st.sectionLatchedSpeed
                        : (st.slifSpeedLimit > 0 ? st.slifSpeedLimit
                        : (st.segSpeedLimit > 0 ? st.segSpeedLimit : pkt.nRoadLimitSpeed)))));
                int secDist;
                boolean hasKnownSecDist = true;
                if (st.rangeCamDist > 0 && st.rangeCamDist < 65535) {
                    secDist = st.rangeCamDist;
                } else if (st.camPopupDistM > 0) {
                    secDist = st.camPopupDistM;
                } else if (camDist > 0) {
                    secDist = camDist;
                } else {
                    secDist = 500;
                    hasKnownSecDist = false;
                }
                int effectiveAvgSpd = resolveSectionAvgSpeedLocked(st, avgSpd, !isStartApproach, nowMs);
                int effectiveSecLimit = computeEffectiveSectionLimit(secLimit, commaSafetyFactorPct);
                boolean releaseSectionCap = updateSectionAvgReleaseLocked(
                        st, isStartApproach, hasKnownSecDist, effectiveSecLimit, effectiveAvgSpd);

                pkt.nSdiType = releaseSectionCap ? 3 : 4;
                pkt.nSdiSpeedLimit = secLimit;
                pkt.nSdiSection = 1;
                pkt.nSdiDist = secDist;
                pkt.nSdiBlockType = releaseSectionCap ? -1 : 2; // -1 releases flat cap to end-gantry curve; 2=inOSEPS
                pkt.nSdiBlockSpeed = secLimit;
                pkt.nSdiBlockDist = secDist;
                pkt.nSdiBlockAverageSpeed = effectiveAvgSpd;
                pkt.uiSectionReleased = releaseSectionCap;
                pkt.uiSectionAvgEstimated = st.sectionAvgIsEstimated;
                pkt.uiSectionEffectiveLimit = effectiveSecLimit;
            } else if (st.redlineSpeed > 0) {
                // Item 1 / 3: Signal + speed camera (or rear signal+speed camera if PLATE_RECOGN)
                pkt.nSdiType = isRearCamera ? 76 : 0;
                pkt.nSdiSpeedLimit = st.redlineSpeed;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if (st.fixedSpeed > 0) {
                // Item 1 / 3: Fixed speed camera (or rear speed camera if PLATE_RECOGN)
                pkt.nSdiType = isRearCamera ? 75 : 1;
                pkt.nSdiSpeedLimit = st.fixedSpeed;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if (st.mobileSpeed > 0) {
                // Item 2: Mobile speed camera
                pkt.nSdiType = 7;
                pkt.nSdiSpeedLimit = st.mobileSpeed;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if ((st.speedInfoType == 5 || st.cameraSafetyAlert == 3) && gen5wCamLimit > 0) {
                // Gen5W Signal + Speed Camera (speedInfoType: 5, cameraSafetyAlert3, speedLimit: 50/60/70...)
                pkt.nSdiType = isRearCamera ? 76 : 0;
                pkt.nSdiSpeedLimit = gen5wCamLimit;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if ((st.speedInfoType == 1 || st.cameraSafetyAlert == 1) && gen5wCamLimit > 0) {
                // Gen5W Fixed Speed Camera (speedInfoType: 1, cameraSafetyAlert1, speedLimit: 30/50/60...)
                pkt.nSdiType = isRearCamera ? 75 : 1;
                pkt.nSdiSpeedLimit = gen5wCamLimit;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if ((st.speedInfoType == 2 || st.speedInfoType == 3 || st.cameraSafetyAlert == 2) && gen5wCamLimit > 0) {
                // Gen5W Mobile / Box Speed Camera (speedInfoType: 2/3, cameraSafetyAlert2)
                pkt.nSdiType = 7;
                pkt.nSdiSpeedLimit = gen5wCamLimit;
                pkt.nSdiDist = camDist > 0 ? camDist : 50;
            } else if (st.nextCamType > 0 && st.nextCamType < 15 && st.nextCamSpdLimit > 0 && st.nextCamDist > 0 && st.nextCamDist < 1023) {
                // Fallback from ADAS SCC_HU_Navi_P
                pkt.nSdiType = (st.nextCamType == 2) ? 7 : 1;
                pkt.nSdiSpeedLimit = st.nextCamSpdLimit;
                pkt.nSdiDist = st.nextCamDist;
            } else if (isSchoolZone) {
                // Item 6: School Zone without fixed camera
                int szDist = camDist > 0 ? camDist : 100;
                pkt.nSdiType = 20;
                pkt.nSdiSpeedLimit = 30;
                pkt.nSdiDist = szDist;
                pkt.nSdiPlusType = 20;
                pkt.nSdiPlusSpeedLimit = 30;
                pkt.nSdiPlusDist = szDist;
                pkt.nRoadLimitSpeed = 30;
            } else if (isSpeedBump) {
                // Item 7: Speed Bump (use live updateNaviWarnDist when present; never clamp up to 60m or mix in SCC nextCamDist)
                int bumpDist = resolveSpeedBumpDistLocked(st, st.camWarnDistM, nowMs);
                pkt.nSdiType = 22;
                pkt.nSdiDist = bumpDist;
                pkt.nSdiPlusType = 22;
                pkt.nSdiPlusDist = bumpDist;
                if (pkt.roadcate <= 1) pkt.roadcate = 4; // Ensure CarrotPilot bump logic (roadcate > 1) activates
            }

            // 3. Secondary SDI (nSdiPlus*) when a camera AND School Zone / Speed Bump are active simultaneously
            if (pkt.nSdiType >= 0 && pkt.nSdiType != 20 && isSchoolZone) {
                pkt.nSdiPlusType = 20;
                pkt.nSdiPlusSpeedLimit = 30;
                pkt.nSdiPlusDist = camDist > 0 ? camDist : 100;
            } else if (pkt.nSdiType >= 0 && pkt.nSdiType != 22 && isSpeedBump) {
                // Primary SDI is a camera/section, so st.camWarnDistM belongs to the primary alert; track bump separately.
                pkt.nSdiPlusType = 22;
                pkt.nSdiPlusDist = resolveSpeedBumpDistLocked(st, 0, nowMs);
                if (pkt.roadcate <= 1) pkt.roadcate = 4;
            }

            // 4. TBT (Route Guidance) mapping
            boolean guiding = st.isGuidanceActive();
            // Only an explicit OFF ROUTE (1) suppresses TBT; invalid/unknown values are normalized to 0 at parse time.
            if (guiding && st.offRouteStatus != 1) {
                int primaryTurn = mapHkmcToCarrotTurnType(st.displayTypeCode, st.tbtDirectionDeg, st.sccNextTurnType1, st.displayTG, st.tollGateFee);
                int primaryDist = st.tbtDistM > 0 ? st.tbtDistM
                        : (st.remainTurnDistM > 0 ? st.remainTurnDistM
                        : (st.sccNextTurnDist1 > 0 && st.sccNextTurnDist1 < 4095 ? st.sccNextTurnDist1
                        : (st.subInfo2Dist2M > 0 && st.subInfo2Dist1M > 0 ? st.subInfo2Dist1M : st.turnListDist1M)));

                pkt.nTBTTurnType = primaryTurn;
                pkt.nTBTDist = Math.max(0, primaryDist);
                pkt.szTBTMainText = !st.crossroadName.isEmpty() ? st.crossroadName
                        : (!st.turnListName1.isEmpty() ? st.turnListName1 : st.displayTypeName);

                // Next (2nd) turn
                int nextTurn = st.sccNextTurnType2 > 0
                        ? mapSccTurnTypeToCarrot(st.sccNextTurnType2)
                        : (st.turnListType2 > 0 ? mapHkmcToCarrotTurnType(st.turnListType2, 0.0, 0, 0, 0) : -1);
                int nextDist = st.subInfo2Dist2M > 0 ? st.subInfo2Dist2M
                        : ((st.subInfo2Dist1M > 0 && st.subInfo2Dist1M != primaryDist) ? st.subInfo2Dist1M
                        : (st.sccNextTurnDist2 > 0 && st.sccNextTurnDist2 < 4095 ? st.sccNextTurnDist2 : st.turnListDist2M));
                if (nextTurn < 0 && nextDist > 0 && isGpsFresh(st, nowMs)) {
                    nextTurn = inferTurnTypeAtDistanceFromPolyline(
                            st.lat, st.lon, latestRoutePolyline, primaryDist + nextDist);
                }
                pkt.nextTurnKnown = (nextTurn > 0);
                if (nextDist > 0 && nextTurn < 0) {
                    nextTurn = 51; // straight/notification if distance is known
                }
                pkt.nTBTTurnTypeNext = nextTurn;
                pkt.nTBTDistNext = Math.max(0, nextDist);
                pkt.szTBTMainTextNext = !st.turnListName2.isEmpty() ? st.turnListName2 : pkt.szTBTMainText;

                pkt.nTBTNextRoadWidth = st.numLanes > 0 ? Math.max(5, st.numLanes * 3) : 9;
                pkt.nGoPosDist = Math.max(0, st.remainDistM);
                pkt.nGoPosTime = Math.max(0, st.remainTimeSec);
                boolean hasDestCoords = st.destLat != 0.0 && st.destLon != 0.0;
                pkt.goalPosX = hasDestCoords ? st.destLon : 0.0;
                pkt.goalPosY = hasDestCoords ? st.destLat : 0.0;
                pkt.szGoalName = (st.destName != null && !st.destName.isEmpty())
                        ? st.destName
                        : (st.destPoiName != null ? st.destPoiName : "");
            } else {
                pkt.nTBTTurnType = -1;
                pkt.nTBTDist = 0;
                pkt.nTBTTurnTypeNext = -1;
                pkt.nTBTDistNext = 0;
                pkt.nGoPosDist = 0;
                pkt.nGoPosTime = 0;
                pkt.goalPosX = 0.0;
                pkt.goalPosY = 0.0;
                pkt.szGoalName = "";
            }

            pkt.szPosRoadName = !st.posRoadName.isEmpty() ? st.posRoadName : st.crossroadName;
            boolean gpsFresh = isGpsFresh(st, nowMs);
            pkt.vpPosPointLat = gpsFresh ? st.lat : 0.0;
            pkt.vpPosPointLon = gpsFresh ? st.lon : 0.0;
            pkt.nPosAngle = normalizeHeadingDeg(st.headingDeg);
            pkt.nPosSpeed = st.posSpeedKph;
        }
        return pkt;
    }

    /**
     * Maps HKMC Navigation$DisplayType (0..46) + Direction angle (0..360) + SCC nextTurnType1
     * to CarrotPilot's turn_type_mapping codes in carrot_serv.py.
     */
    public static int mapHkmcToCarrotTurnType(int displayType, double directionDeg, int sccTurnType1, int displayTG, int tollFee) {
        if (displayTG == 1 && tollFee > 0 && (displayType == 11 || displayType == 2)) {
            return 153; // TollGate (xTurnInfo = 6)
        }
        switch (displayType) {
            case 0:
            case 1:
            case 6:
            case 7:
            case 8:
            case 9:
            case 10:
                return -1; // No active turn guidance
            case 3:
            case 4:
            case 5:
                return 201; // ARRIVED / NEAR DESTINATION
            case 2:
            case 11:
            case 67:
                if (sccTurnType1 > 0 && sccTurnType1 != 11) {
                    int sccMapped = mapSccTurnTypeToCarrot(sccTurnType1);
                    if (sccMapped > 0) return sccMapped;
                }
                return 51; // FOLLOW STREET (straight)
            case 12:
                return (directionDeg > 180.0 && directionDeg < 360.0) ? 7 : 6; // CHANGE LANE left/right
            case 13:
            case 14:
            case 15:
            case 16:
            case 34:
                // TURN: Use Direction angle (0~360 deg, 90=Right, 270=Left, 180=U-turn)
                if (directionDeg >= 20.0 && directionDeg <= 115.0) return 13; // Turn Right
                if (directionDeg > 115.0 && directionDeg <= 165.0) return 19; // Sharp Right
                if (directionDeg > 165.0 && directionDeg < 195.0) return 14;  // U-Turn
                if (directionDeg >= 195.0 && directionDeg < 245.0) return 16; // Sharp Left
                if (directionDeg >= 245.0 && directionDeg <= 340.0) return 12; // Turn Left
                if (sccTurnType1 > 0) {
                    int sccMapped = mapSccTurnTypeToCarrot(sccTurnType1);
                    if (sccMapped > 0) return sccMapped;
                }
                // Direction invalid (-1, e.g. 1912.5 sentinel) or near-straight (340..20 deg): never guess a right turn,
                // which would make CarrotPilot slow down to turn speed. Send a plain straight notification instead.
                return 51;
            case 17:
            case 19:
            case 20:
            case 23:
            case 36:
            case 39:
            case 40:
                return 101; // EXIT RIGHT / SERVICE ROAD RIGHT / RAMP RIGHT
            case 18:
            case 21:
            case 22:
            case 24:
            case 41:
            case 42:
                return 102; // EXIT LEFT / SERVICE ROAD LEFT / RAMP LEFT
            case 25:
            case 26:
                return (directionDeg > 180.0 && directionDeg < 360.0) ? 7 : 6; // FORK-2 / FORK-3
            case 27:
            case 28:
            case 29:
            case 30:
            case 32:
            case 33:
            case 35:
            case 37:
                return 131; // ROUNDABOUT / SQUARE -> rotary
            case 31:
            case 38:
                return 14;  // U TURN
            case 43:
            case 45:
                return 43;  // OVERPASS RIGHT / UNDERPASS RIGHT -> fork right
            case 44:
            case 46:
                return 44;  // OVERPASS LEFT / UNDERPASS LEFT -> fork left
            default:
                return 51;
        }
    }

    public static int mapSccTurnTypeToCarrot(int sccTurnType) {
        switch (sccTurnType) {
            case 12: return 12;  // Left
            case 13: return 13;  // Right
            case 14: return 14;  // U-Turn
            case 16: return 16;  // Sharp left
            case 17: return 101; // Exit right
            case 18: return 102; // Exit left
            case 19: return 19;  // Sharp right
            // 31 is the all-1s invalid sentinel, NOT a U-turn: mapping it to 14 makes CarrotPilot
            // target 1 km/h (xTurnInfo=7) from 1000 m out on a straight road.
            default: return -1;
        }
    }

    /** SCC_HU_Navi_P nextTurnType: 0 = none, 31 (5-bit all-1s) = invalid. Both normalize to 0. */
    static int normalizeSccTurnType(int t) {
        return (t <= 0 || t >= 31) ? 0 : t;
    }

    /** SCC_HU_Navi_P offRouteStatus: 7 (3-bit all-1s) = invalid -> 0 (unknown / not off-route). */
    static int normalizeOffRouteStatus(int v) {
        return (v < 0 || v >= 7) ? 0 : v;
    }

    private static void applyDisplayTypeStringLocked(NavState st, String raw) {
        if (raw == null) return;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return;
        String u = trimmed.toUpperCase(Locale.US);

        if (u.contains("UNKNOWN DISPLAY TYPE")) {
            int pStart = u.indexOf("0X");
            int hexCode = -1;
            if (pStart >= 0) {
                int pEnd = pStart + 2;
                while (pEnd < u.length() && Character.digit(u.charAt(pEnd), 16) >= 0) {
                    pEnd++;
                }
                if (pEnd > pStart + 2) {
                    try {
                        hexCode = Integer.parseInt(u.substring(pStart + 2, pEnd), 16);
                    } catch (Exception ignored) {
                    }
                }
            }
            if (hexCode == 0x72) {
                st.displayTypeCode = 2;
                st.displayTypeName = "목적지 방향";
            } else {
                st.displayTypeCode = 11;
                st.displayTypeName = "직진 주행";
            }
            return;
        }

        // Check if raw is an integer code or hex (e.g. "13" or "0x72")
        int numeric = -1;
        if (u.startsWith("0X")) {
            try {
                numeric = Integer.parseInt(u.substring(2), 16);
            } catch (Exception ignored) {
            }
        } else {
            numeric = parseIntSafe(u, -1);
        }
        if (numeric == 0x72) {
            st.displayTypeCode = 2;
            st.displayTypeName = "목적지 방향";
            return;
        }
        if (numeric >= 0 && numeric <= 46) {
            st.displayTypeCode = numeric;
            st.displayTypeName = "";
            return;
        }
        if (numeric > 46) {
            // In Gen5W com.mnsoft.navi [IL TBT Info - 0x4E], DisplayType = 0x42/0x43 is emitted during
            // straight road-following guidance (>300m before the next turn). Map to 11 (FOLLOW STREET / 직진).
            st.displayTypeCode = 11;
            st.displayTypeName = "직진 주행";
            return;
        }

        if (u.contains("NO ROUTE GUIDANCE") || u.contains("COMPASS")) {
            st.displayTypeCode = 8;
            st.displayTypeName = "";
        } else if (u.contains("DIRECTION TO DESTINATION")) {
            st.displayTypeCode = 2;
            st.displayTypeName = "목적지 방향";
        } else if (u.contains("RECALC ROUTE")) {
            st.displayTypeCode = 10;
            st.displayTypeName = "경로 재탐색";
        } else if (u.contains("CALC ROUTE")) {
            st.displayTypeCode = 9;
            st.displayTypeName = "경로 탐색 중";
        } else if (u.contains("OFF ROAD")) {
            st.displayTypeCode = 6;
            st.displayTypeName = "";
        } else if (u.contains("OFF MAP")) {
            st.displayTypeCode = 7;
            st.displayTypeName = "";
        } else if (u.contains("ARRIVED")) {
            st.displayTypeCode = 3;
            st.displayTypeName = "목적지 도착";
        } else if (u.contains("NEAR DESTINATION")) {
            st.displayTypeCode = 4;
            st.displayTypeName = "목적지 부근";
        } else if (u.contains("FOLLOW STREET")) {
            st.displayTypeCode = 11;
            st.displayTypeName = "직진 주행";
        } else if (u.contains("PREPARE U TURN") || u.equals("U TURN") || u.contains("U-TURN")) {
            st.displayTypeCode = 31;
            st.displayTypeName = "유턴";
        } else if (u.contains("EXIT RIGHT RAMP UP")) {
            st.displayTypeCode = 39;
            st.displayTypeName = "우측 출구";
        } else if (u.contains("EXIT RIGHT RAMP DOWN")) {
            st.displayTypeCode = 40;
            st.displayTypeName = "우측 출구";
        } else if (u.contains("EXIT LEFT RAMP UP")) {
            st.displayTypeCode = 41;
            st.displayTypeName = "좌측 출구";
        } else if (u.contains("EXIT LEFT RAMP DOWN")) {
            st.displayTypeCode = 42;
            st.displayTypeName = "좌측 출구";
        } else if (u.contains("EXIT RIGHT")) {
            st.displayTypeCode = 17;
            st.displayTypeName = "우측 출구";
        } else if (u.contains("EXIT LEFT")) {
            st.displayTypeCode = 18;
            st.displayTypeName = "좌측 출구";
        } else if (u.contains("SERVICE ROAD RIGHT")) {
            st.displayTypeCode = 23;
            st.displayTypeName = "우측 옆길";
        } else if (u.contains("SERVICE ROAD LEFT")) {
            st.displayTypeCode = 24;
            st.displayTypeName = "좌측 옆길";
        } else if (u.contains("OVERPASS RIGHT")) {
            st.displayTypeCode = 43;
            st.displayTypeName = "우측 고가도로";
        } else if (u.contains("OVERPASS LEFT")) {
            st.displayTypeCode = 44;
            st.displayTypeName = "좌측 고가도로";
        } else if (u.contains("UNDERPASS RIGHT")) {
            st.displayTypeCode = 45;
            st.displayTypeName = "우측 지하차도";
        } else if (u.contains("UNDERPASS LEFT")) {
            st.displayTypeCode = 46;
            st.displayTypeName = "좌측 지하차도";
        } else if (u.contains("ROUNDABOUT") || u.contains("ROUNABOUT")) {
            st.displayTypeCode = 27;
            st.displayTypeName = "회전교차로";
        } else if (u.contains("SQUARE")) {
            st.displayTypeCode = 29;
            st.displayTypeName = "광장 교차로";
        } else if (u.contains("FORK")) {
            st.displayTypeCode = 25;
            st.displayTypeName = "분기점";
        } else if (u.contains("CHANGE LANE")) {
            st.displayTypeCode = 12;
            st.displayTypeName = "차선 변경";
        } else if (u.contains("TURN")) {
            st.displayTypeCode = 13;
            st.displayTypeName = "";
        } else if (u.contains("NO SYMBOL")) {
            st.displayTypeCode = 0;
            st.displayTypeName = "";
        } else if (u.contains("NO INFO")) {
            st.displayTypeCode = 1;
            st.displayTypeName = "";
        } else {
            st.displayTypeName = trimmed;
        }
    }

    /**
     * Converts TBT SubInfo time fields (0x4D) to remaining duration in seconds (nGoPosTime).
     * timeType == 2 (NECESSARY TIME): hh:mm is remaining duration (hh * 3600 + mm * 60).
     * timeType == 1 (ESTIMATE TIME OF ARRIVAL): hh:mm is clock arrival time in Asia/Seoul (KST).
     */
    private static void applySubInfoTimeLocked(NavState st, int timeType, int hh, int mm) {
        if (hh < 0 || hh >= 24 || mm < 0 || mm >= 60) {
            return;
        }
        if (timeType == 2) {
            st.remainTimeSec = (hh * 3600) + (mm * 60);
        } else if (timeType == 1) {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Seoul"));
            int nowH = cal.get(Calendar.HOUR_OF_DAY);
            int nowM = cal.get(Calendar.MINUTE);
            int diffMin = (hh * 60 + mm) - (nowH * 60 + nowM);
            if (diffMin < 0 && diffMin >= -720 && hh < 12 && nowH >= 12) {
                diffMin += 720;
            } else if (diffMin < 0) {
                diffMin += 1440;
            }
            if (diffMin == 0 && st.remainDistM > 0) {
                st.remainTimeSec = 60;
            } else if (diffMin > 0 && diffMin <= 720) {
                st.remainTimeSec = diffMin * 60;
            }
        }
    }

    // =========================================================================
    // STRING & HEX DECODERS FOR HKMC TP PACKETS (CrossName, DestName, TurnList)
    // =========================================================================

    /**
     * com.mnsoft.navi's sendCluster_H_U_Navi_T_TurnName() encodes strings via:
     *   new String(orig.getBytes("UTF-16"), "UnicodeLittle")
     * which prepends \uFFFE and byte-swaps every UTF-16 code unit so that
     * ClusterService's Utils.convertString(..., "UTF-16LE") outputs FE FF + UTF-16BE!
     * This method transparently reverses that byte-swap when present.
     */
    public static String decodeMnsoftTpString(String s) {
        if (s == null || s.isEmpty()) return "";
        if (s.charAt(0) == '\uFFFE') {
            byte[] leBytes = s.getBytes(UTF16LE);
            return cleanDecodedString(new String(leBytes, UTF16));
        }
        if (s.charAt(0) == '\uFEFF') {
            return cleanDecodedString(s.substring(1));
        }
        // Check if characters are byte-swapped Hangul (e.g. 0x00AC instead of 0xAC00)
        int swappedHangul = 0;
        int normalHangul = 0;
        for (int i = 0; i < s.length(); i++) {
            int c = s.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) normalHangul++;
            int swapped = ((c & 0xFF) << 8) | ((c >> 8) & 0xFF);
            if (swapped >= 0xAC00 && swapped <= 0xD7A3) swappedHangul++;
        }
        if (swappedHangul > normalHangul) {
            byte[] leBytes = s.getBytes(UTF16LE);
            return cleanDecodedString(new String(leBytes, UTF16BE));
        }
        return cleanDecodedString(s);
    }

    public static String decodeTpHexCrossName(String hexLine) {
        byte[] raw = parseHexBytes(hexLine);
        if (raw.length < 4) return "";
        // Skip 0xF0 TP header byte if present
        int start = ((raw[0] & 0xFF) == 0xF0) ? 1 : 0;
        return decodeUtf16FromTpBytes(raw, start, raw.length);
    }

    public static String decodeTpHexDestName(String hexLine) {
        byte[] raw = parseHexBytes(hexLine);
        if (raw.length < 4) return "";
        // In updateTPFlexibleDestinationName, byte 0 is 0xF4, byte 1 is dest type (0..3), string starts at offset 2 (or 1)
        int start = 0;
        if ((raw[0] & 0xFF) == 0xF4) {
            start = (raw.length > 4 && ((raw[2] & 0xFF) == 0xFE || (raw[2] & 0xFF) == 0xFF)) ? 2 : 1;
        }
        return decodeUtf16FromTpBytes(raw, start, raw.length);
    }

    private static void decodeTpHexTurnListLocked(String hexLine, NavState st) {
        byte[] raw = parseHexBytes(hexLine);
        if (raw.length < 12) return;
        // TurnList starts with 0xF2; each entry in updateTPTurnList is 40 bytes (or variable in New)
        // Extract any embedded UTF-16 strings (marked by FE FF BOM)
        List<String> names = new ArrayList<String>();
        for (int i = 0; i < raw.length - 3; i++) {
            if ((raw[i] & 0xFF) == 0xFE && (raw[i + 1] & 0xFF) == 0xFF) {
                String s = decodeUtf16FromTpBytes(raw, i, Math.min(raw.length, i + 40));
                if (!s.isEmpty()) {
                    names.add(s);
                }
            }
        }
        if (names.size() >= 1 && !names.get(0).isEmpty()) {
            st.turnListName1 = names.get(0);
        }
        if (names.size() >= 2 && !names.get(1).isEmpty()) {
            st.turnListName2 = names.get(1);
        }
    }

    public static String decodeUtf16FromTpBytes(byte[] buf, int start, int limit) {
        if (buf == null || start >= limit || start >= buf.length) return "";
        int end = Math.min(limit, buf.length);
        boolean bigEndian = false;
        if (start + 1 < end) {
            int b0 = buf[start] & 0xFF;
            int b1 = buf[start + 1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) {
                bigEndian = true;
                start += 2;
            } else if (b0 == 0xFF && b1 == 0xFE) {
                bigEndian = false;
                start += 2;
            }
        }
        int validEnd = start;
        while (validEnd + 1 < end) {
            int b0 = buf[validEnd] & 0xFF;
            int b1 = buf[validEnd + 1] & 0xFF;
            if (b0 == 0 && b1 == 0) break;
            validEnd += 2;
        }
        if (validEnd <= start) return "";
        byte[] slice = new byte[validEnd - start];
        System.arraycopy(buf, start, slice, 0, slice.length);
        String decoded = new String(slice, bigEndian ? UTF16BE : UTF16LE);
        return cleanDecodedString(decoded);
    }

    private static String cleanDecodedString(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u0000' || c == '\uFEFF' || c == '\uFFFE') continue;
            if (c >= 0x20) sb.append(c);
        }
        return sb.toString().trim();
    }

    public static byte[] parseHexBytes(String hex) {
        if (hex == null || hex.isEmpty()) return new byte[0];
        String[] tokens = hex.trim().split("\\s+");
        ByteArrayOutputStream out = new ByteArrayOutputStream(tokens.length);
        for (String tok : tokens) {
            if (tok.length() == 2) {
                try {
                    out.write(Integer.parseInt(tok, 16));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return out.toByteArray();
    }

    // =========================================================================
    // UNIT & SPEED HELPERS
    // =========================================================================

    private static int normalizeTrapSpeed(int val) {
        if (val <= 0 || val == 15 || val >= 254) return 0;
        // In dumpsys / SCC_HU_Navi_P, Fixed Speed = 6 means 60 km/h (1..14 -> 10..140 km/h; 15 is 0xF invalid)
        if (val >= 1 && val <= 14) return val * 10;
        return val;
    }

    private static void refreshRoadLimitLocked(NavState st) {
        if (st.warningZone == 2 || st.warningZone2 == 2) {
            st.nRoadLimitSpeed = 30;
            return;
        }
        if (st.trapSpeedLimit >= 20 && st.trapSpeedLimit <= 140) {
            st.nRoadLimitSpeed = st.trapSpeedLimit;
        } else if (st.slifSpeedLimit >= 20 && st.slifSpeedLimit <= 140) {
            st.nRoadLimitSpeed = st.slifSpeedLimit;
        } else if (st.segSpeedLimit >= 20 && st.segSpeedLimit <= 140) {
            st.nRoadLimitSpeed = st.segSpeedLimit;
        } else if (st.fixedSpeed >= 20 && st.fixedSpeed <= 140) {
            st.nRoadLimitSpeed = st.fixedSpeed;
        } else if (st.redlineSpeed >= 20 && st.redlineSpeed <= 140) {
            st.nRoadLimitSpeed = st.redlineSpeed;
        }
        if (st.nRoadLimitSpeed >= 90 && st.curRoadClass <= 1) {
            st.roadcate = 1;
        } else if (st.roadcate <= 1 && st.nRoadLimitSpeed < 90 && st.curRoadClass > 1) {
            st.roadcate = 4;
        }
    }

    private static void updateRoadCateFromClassLocked(NavState st, int cls) {
        // HKMC road class: 0/1 = Freeway/Motorway, 2..7 = National/Local/City roads
        if (cls == 0 || cls == 1) {
            st.roadcate = 1;
        } else {
            st.roadcate = 4;
        }
    }

    /**
     * Converts HKMC distance + scale/unit to meters.
     * For updateNaviWarnDist (isDistanceUnit=false): 0=METER, 1=KILO_METER, 2=MILE
     * For DistanceUnit (isDistanceUnit=true): 1=METER, 2=KILO-METER, 3=MILE, 4=FEET
     */
    private static int convertDistToMeters(int overDec, int underDec, int unit, boolean isDistanceUnit) {
        if (overDec < 0 || overDec >= 65535) return 0;
        double val = overDec + (underDec > 0 && underDec < 10 ? underDec * 0.1 : 0.0);
        return convertFloatDistToMeters(val, unit, isDistanceUnit);
    }

    private static int convertFloatDistToMeters(double val, int unit, boolean isDistanceUnit) {
        if (val <= 0.0 || Double.isNaN(val) || Double.isInfinite(val)) return 0;
        if (isDistanceUnit) {
            switch (unit) {
                case 1: return (int) Math.round(val);          // METER
                case 2: return (int) Math.round(val * 1000.0); // KILO-METER
                case 3: return (int) Math.round(val * 1609.34);// MILE
                case 4: return (int) Math.round(val * 0.3048); // FEET
                default: return 0;
            }
        } else {
            switch (unit) {
                case 0: return (int) Math.round(val);          // METER
                case 1: return (int) Math.round(val * 1000.0); // KILO_METER
                case 2: return (int) Math.round(val * 1609.34);// MILE
                default: return (int) Math.round(val);
            }
        }
    }

    private static int parseDistanceWithUnitText(String text) {
        if (text == null || text.isEmpty()) return 0;
        String u = text.toUpperCase(Locale.US);
        if (u.contains("NONE") || u.contains("INVALID") || u.contains("ERROR")) return 0;
        double val = parseLeadingDouble(u, 0.0);
        if (val <= 0.0) return 0;
        if (u.contains("KILO") || u.endsWith("KM") || u.contains(" KM")) {
            return (int) Math.round(val * 1000.0);
        }
        if (u.contains("MILE") || u.endsWith("MI")) {
            return (int) Math.round(val * 1609.34);
        }
        if (u.contains("FEET") || u.endsWith("FT")) {
            return (int) Math.round(val * 0.3048);
        }
        return (int) Math.round(val);
    }

    private static Map<String, Integer> extractIntMap(String line) {
        Map<String, Integer> map = new LinkedHashMap<String, Integer>();
        Matcher m = KV_INT_PATTERN.matcher(line);
        while (m.find()) {
            map.put(m.group(1), parseIntSafe(m.group(2), 0));
        }
        return map;
    }

    private static int extractKeyInt(String line, String regex, int def) {
        Matcher m = Pattern.compile(regex).matcher(line);
        if (m.find()) {
            return parseIntSafe(m.group(1), def);
        }
        return def;
    }

    private static int extractIntAfter(String line, String token, int def) {
        int idx = line.indexOf(token);
        if (idx < 0) return def;
        return (int) parseLeadingDouble(line.substring(idx + token.length()).trim(), def);
    }

    private static double extractDoubleAfter(String line, String token) {
        int idx = line.indexOf(token);
        if (idx < 0) return -1.0;
        return parseLeadingDouble(line.substring(idx + token.length()).trim(), -1.0);
    }

    private static String extractBundleStr(String line, String key) {
        int idx = line.indexOf(key);
        if (idx < 0) return "";
        String sub = line.substring(idx + key.length());
        int end = sub.indexOf(',');
        int endBrace = sub.indexOf('}');
        if (end < 0 || (endBrace >= 0 && endBrace < end)) end = endBrace;
        return (end >= 0 ? sub.substring(0, end) : sub).trim();
    }

    private static String substringAfter(String s, String token) {
        int idx = s.indexOf(token);
        return idx >= 0 ? s.substring(idx + token.length()) : "";
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null) return def;
        try {
            String t = s.trim();
            if (t.startsWith("0x") || t.startsWith("0X")) {
                return Integer.parseInt(t.substring(2), 16);
            }
            return Integer.parseInt(t);
        } catch (Exception e) {
            return def;
        }
    }

    private static double parseLeadingDouble(String s, double def) {
        if (s == null || s.isEmpty()) return def;
        Matcher m = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(s);
        if (m.find()) {
            try {
                return Double.parseDouble(m.group(1));
            } catch (Exception e) {
                return def;
            }
        }
        return def;
    }

    // =========================================================================
    // TRACE FILE & SHELL HELPERS
    // =========================================================================

    public static void setProcessArgV0(String name) {
        if (name == null || name.isEmpty()) return;
        try {
            Class.forName("android.os.Process")
                    .getMethod("setArgV0", String.class)
                    .invoke(null, name);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureRamTmpDir() {
        try {
            File ramDir = new File(RAM_TMP_DIR);
            if (!ramDir.exists()) {
                ramDir.mkdirs();
            }
            ramDir.setReadable(true, false);
            ramDir.setWritable(true, false);
            ramDir.setExecutable(true, false);
        } catch (Throwable ignored) {
        }
    }

    static synchronized void appendTraceLine(File traceFile, String line) {
        if (traceFile == null) return;
        try {
            File parent = traceFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (traceFile.exists() && traceFile.length() >= TRACE_MAX_BYTES) {
                File old = new File(traceFile.getAbsolutePath() + ".old");
                if (old.exists()) old.delete();
                traceFile.renameTo(old);
            }
            FileOutputStream fos = new FileOutputStream(traceFile, true);
            try {
                String stamped = System.currentTimeMillis() + " " + line + "\n";
                fos.write(stamped.getBytes(UTF8));
            } finally {
                fos.close();
            }
        } catch (Exception ignored) {
        }
    }

    static String readLines(InputStream input, int maxLines) throws IOException {
        BufferedReader br = new BufferedReader(new InputStreamReader(input, UTF8));
        StringBuilder sb = new StringBuilder();
        String line;
        int count = 0;
        while ((line = br.readLine()) != null) {
            sb.append(line).append('\n');
            if (maxLines > 0 && ++count >= maxLines) break;
        }
        return sb.toString();
    }

    public static String execCommandCapture(String[] cmd, int maxLines) {
        Process proc = null;
        try {
            proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (InputStream input = proc.getInputStream()) {
                return readLines(input, maxLines);
            }
        } catch (Exception e) {
            return "";
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    public static final class CommandResult {
        public final int exitCode;
        public final String output;
        public final boolean timedOut;

        public CommandResult(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output != null ? output : "";
            this.timedOut = timedOut;
        }
    }

    public static CommandResult execCommandWithStatus(String[] cmd, final long timeoutMs) {
        Process proc = null;
        Thread timerThread = null;
        final boolean[] timedOut = new boolean[]{false};
        StringBuilder sb = new StringBuilder();
        try {
            proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process pRef = proc;
            if (timeoutMs > 0L) {
                timerThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Thread.sleep(timeoutMs);
                            timedOut[0] = true;
                            try { pRef.destroy(); } catch (Throwable ignored) {}
                        } catch (InterruptedException ignored) {
                        }
                    }
                }, "CmdTimeout");
                timerThread.setDaemon(true);
                timerThread.start();
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), UTF8));
            try {
                String line;
                int keptLines = 0;
                while ((line = br.readLine()) != null) {
                    if (keptLines < 200) {
                        sb.append(line).append('\n');
                        keptLines++;
                    }
                }
            } finally {
                try { br.close(); } catch (Exception ignored) {}
            }
            int code = proc.waitFor();
            if (timerThread != null) timerThread.interrupt();
            if (timedOut[0]) {
                return new CommandResult(-2, sb.toString(), true);
            }
            return new CommandResult(code, sb.toString(), false);
        } catch (Exception e) {
            if (timerThread != null) timerThread.interrupt();
            if (sb.length() == 0 && e.getMessage() != null) {
                sb.append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
            }
            return new CommandResult(timedOut[0] ? -2 : -1, sb.toString(), timedOut[0]);
        } finally {
            if (timerThread != null) timerThread.interrupt();
            if (proc != null) {
                try { proc.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    public static void enableMnsoftClusterLogging() {
        execCommandCapture(new String[]{
                "/system/bin/am", "broadcast",
                "-a", "com.android.Eng.LogSetting",
                "--eia", "intArray", "0,0,0,0,0,0,0,0,0,0,0,0,0,0,0"
        }, 10);
    }

    private static boolean needsClusterWake(long now, long lastWake, long lastMnsoftLog) {
        return (now < lastWake || now - lastWake > 60000L)
                && (lastMnsoftLog == 0L || now < lastMnsoftLog || now - lastMnsoftLog > 5000L);
    }

    private static boolean traceSampleDue(boolean fullTrace, long now, long last) {
        return fullTrace || last == 0L || now < last || now - last >= TRACE_SAMPLE_MS;
    }

    // =========================================================================
    // DAEMON MODE: 7705 DISCOVERY + LOGCAT + DUMPSYS + 7706 5HZ TRANSMITTER
    // =========================================================================

    private static volatile String discoveredCarrotIp = "";
    private static volatile long discoveredCarrotTimeMs = 0L;
    private static volatile double carrotVEgoKph = 0.0;
    private static volatile boolean commaTxEnabled = true;
    private static volatile boolean sectionAvgControlEnabled = false;
    private static volatile int bumpFallbackStartDistM = BUMP_FALLBACK_DEFAULT_DIST_M;
    private static volatile int commaSafetyFactorPct = SAFETY_FACTOR_DEFAULT_PCT;
    private static volatile boolean commaSafetyFactorSynced = false;
    private static volatile long commaSafetyFactorSyncMs = 0L;
    private static volatile String commaSafetyFactorSourceIp = "";
    private static volatile CarrotPacket latestSentPacket = null;
    private static volatile String latestTargetsStr = "[]";
    private static volatile WlanSnapshot latestNetwork = new WlanSnapshot(0L, Collections.<WlanNetInfo>emptyList(), null);
    private static volatile boolean udp7705Bound;
    private static volatile int latestRoutePointsCount = 0;
    private static volatile List<double[]> latestRoutePolyline = Collections.emptyList();
    private static volatile String latestRouteStatus = "idle";
    private static volatile String lastAutoUpdateStatus = "내비 켜질 때 1회 자동 확인 (대기 중)";
    private static volatile long lastWarmWakeUpdateMs = System.currentTimeMillis();
    private static final Object AUTO_UPDATE_LOCK = new Object();
    private static volatile boolean autoUpdateInProgress = false;

    public static void triggerBackgroundAutoUpdate(final String installDir, final long delayMs, final boolean fromUi) {
        synchronized (AUTO_UPDATE_LOCK) {
            if (autoUpdateInProgress) {
                return;
            }
            autoUpdateInProgress = true;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (delayMs > 0L) {
                        try { Thread.sleep(delayMs); } catch (InterruptedException ignored) {}
                    }
                    String nowStr = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                    int rc = runAutoUpdate("GRT47", "HKG_5W_CarrotNavi", "main", installDir, false);
                    if (rc == 0) {
                        lastAutoUpdateStatus = "최신 버전 유지 중 (v" + BRIDGE_VERSION + ", 확인: " + nowStr + ")";
                        if (fromUi) {
                            StatusDashboardOverlay.notifyUpdateResult(0, nowStr);
                        }
                    } else if (rc == 10) {
                        lastAutoUpdateStatus = "새 버전 적용 완료 -> 데몬 재시작 중 (" + nowStr + ")";
                        if (fromUi) {
                            StatusDashboardOverlay.notifyUpdateResult(10, nowStr);
                        }
                        try {
                            ensureRamTmpDir();
                            writeBytesNoSync(new File(OTA_RESTART_FLAG_PATH), "1".getBytes(UTF8));
                        } catch (Exception ignored) {
                        }
                        try { Thread.sleep(1200L); } catch (InterruptedException ignored) {}
                        System.exit(0); // Watchdog in bridge-daemon.sh immediately restarts updated JAR
                    } else if (rc == 11) {
                        lastAutoUpdateStatus = "분할화면 패널 자동 설치 완료 (v" + BRIDGE_VERSION + ", 확인: " + nowStr + ")";
                        if (fromUi) {
                            StatusDashboardOverlay.notifyUpdateResult(11, nowStr);
                        }
                        UpdatePopupInfo panelPopup = consumePendingUpdatePopup();
                        if (panelPopup != null) {
                            StatusDashboardOverlay.showUpdatePopup(panelPopup);
                        }
                    } else if (fromUi) {
                        StatusDashboardOverlay.notifyUpdateResult(rc, nowStr);
                    }
                } finally {
                    synchronized (AUTO_UPDATE_LOCK) {
                        autoUpdateInProgress = false;
                    }
                }
            }
        }, "CarrotAutoUpdater").start();
    }

    public static boolean loadCommaTxEnabledConfig(String installDir) {
        try {
            File conf = new File(installDir, "config/comma_tx_enabled.conf");
            if (conf.isFile()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(conf), UTF8));
                try {
                    String s = br.readLine();
                    if (s != null) {
                        s = s.trim();
                        if ("0".equals(s) || "false".equalsIgnoreCase(s)) return false;
                        if ("1".equals(s) || "true".equalsIgnoreCase(s)) return true;
                    }
                } finally {
                    br.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static void setSectionAvgControlEnabled(boolean enabled) {
        sectionAvgControlEnabled = enabled;
    }

    public static boolean isSectionAvgControlEnabled() {
        return sectionAvgControlEnabled;
    }

    public static boolean loadSectionAvgControlConfig(String installDir) {
        try {
            File conf = new File(installDir, "config/section_avg_control.conf");
            if (conf.isFile()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(conf), UTF8));
                try {
                    String s = br.readLine();
                    if (s != null) {
                        s = s.trim();
                        if ("1".equals(s) || "true".equalsIgnoreCase(s)) return true;
                        if ("0".equals(s) || "false".equalsIgnoreCase(s)) return false;
                    }
                } finally {
                    br.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static int clampBumpFallbackStartDistM(int distM) {
        if (distM < BUMP_FALLBACK_MIN_DIST_M) return BUMP_FALLBACK_MIN_DIST_M;
        if (distM > BUMP_FALLBACK_MAX_DIST_M) return BUMP_FALLBACK_MAX_DIST_M;
        return distM;
    }

    public static void setBumpFallbackStartDistM(int distM) {
        bumpFallbackStartDistM = clampBumpFallbackStartDistM(distM);
    }

    public static int getBumpFallbackStartDistM() {
        return bumpFallbackStartDistM;
    }

    public static int loadBumpFallbackDistConfig(String installDir) {
        try {
            File conf = new File(installDir, "config/bump_fallback_dist.conf");
            if (conf.isFile()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(conf), UTF8));
                try {
                    String s = br.readLine();
                    if (s != null) {
                        int val = Integer.parseInt(s.trim());
                        return clampBumpFallbackStartDistM(val);
                    }
                } finally {
                    br.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return BUMP_FALLBACK_DEFAULT_DIST_M;
    }

    public static void saveBumpFallbackDistConfig(String installDir, int distM) {
        int clamped = clampBumpFallbackStartDistM(distM);
        File conf = new File(installDir, "config/bump_fallback_dist.conf");
        try {
            writeBytesAtomic(conf, (clamped + "\n").getBytes(UTF8));
        } catch (Throwable ignored) {
        }
    }

    private static final Pattern SAFETY_FACTOR_JSON_PATTERN = Pattern.compile(
            "\"AutoNaviSpeedSafetyFactor\"\\s*:\\s*\"?(-?\\d+(?:\\.\\d+)?)\"?");

    public static void setCommaSafetyFactorPct(int pct, boolean synced) {
        if (pct <= 0) {
            commaSafetyFactorPct = SAFETY_FACTOR_DEFAULT_PCT;
        } else {
            commaSafetyFactorPct = Math.max(SAFETY_FACTOR_MIN_PCT, Math.min(SAFETY_FACTOR_MAX_PCT, pct));
        }
        commaSafetyFactorSynced = synced;
    }

    public static int getCommaSafetyFactorPct() {
        return commaSafetyFactorPct;
    }

    public static boolean isCommaSafetyFactorSynced() {
        return commaSafetyFactorSynced;
    }

    public static int computeEffectiveSectionLimit(int rawSecLimit, int safetyFactorPct) {
        if (rawSecLimit <= 0) return 0;
        int pct = safetyFactorPct <= 0
                ? SAFETY_FACTOR_DEFAULT_PCT
                : Math.max(SAFETY_FACTOR_MIN_PCT, Math.min(SAFETY_FACTOR_MAX_PCT, safetyFactorPct));
        return (int) Math.round(rawSecLimit * (pct / 100.0));
    }

    public static int parseAutoNaviSpeedSafetyFactorPct(String json) {
        if (json == null || json.isEmpty()) return -1;
        if (json.contains("\"ok\": false") || json.contains("\"ok\":false")) return -1;
        Matcher m = SAFETY_FACTOR_JSON_PATTERN.matcher(json);
        if (!m.find()) return -1;
        try {
            double raw = Double.parseDouble(m.group(1));
            int rounded = (int) Math.round(raw);
            if (rounded < 50 || rounded > 150) return -1;
            return Math.max(SAFETY_FACTOR_MIN_PCT, Math.min(SAFETY_FACTOR_MAX_PCT, rounded));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String fetchHttpBodyOnLan(String ip, int port, String path,
                                             int connectTimeoutMs, int readTimeoutMs) {
        if (ip == null || ip.isEmpty() || path == null || path.isEmpty()) return "";
        Socket sock = null;
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(ip, port), connectTimeoutMs);
            sock.setSoTimeout(readTimeoutMs);
            OutputStream out = sock.getOutputStream();
            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + ip + ":" + port + "\r\n"
                    + "Connection: close\r\n"
                    + "Accept: application/json\r\n\r\n";
            out.write(req.getBytes(UTF8));
            out.flush();

            InputStream in = sock.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            byte[] buf = new byte[1024];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1) {
                int take = Math.min(n, 16384 - total);
                if (take > 0) {
                    baos.write(buf, 0, take);
                    total += take;
                }
                if (total >= 16384) break;
            }
            String raw = new String(baos.toByteArray(), UTF8);
            int headerEnd = raw.indexOf("\r\n\r\n");
            int sepLen = 4;
            if (headerEnd < 0) {
                headerEnd = raw.indexOf("\n\n");
                sepLen = 2;
            }
            if (headerEnd < 0) return "";
            String header = raw.substring(0, headerEnd);
            if (!header.startsWith("HTTP/1.1 200") && !header.startsWith("HTTP/1.0 200")) {
                return "";
            }
            return raw.substring(headerEnd + sepLen).trim();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (sock != null) {
                try { sock.close(); } catch (Exception ignored) {}
            }
        }
    }

    public static boolean isWarmWakeNaviOnLine(String line) {
        if (line == null || line.isEmpty()) return false;
        return line.contains("ACC Status Changed : 0 -> 1")
                || line.contains("Broadcasting ACC Status (not buffering) : 1")
                || line.contains("SCREEN_ON broadcast has arrived")
                || line.contains("ACTION_POST_QUICKBOOT")
                || line.contains("com.mobis.intent.ACTION_POWER_ON");
    }

    // MAP button 3-press detector state
    private static final Object MAP_KEY_LOCK = new Object();
    private static long lastMapKeySignalMs = 0L;
    private static long firstMapPressWindowMs = 0L;
    private static int mapPressCounter = 0;

    /**
     * Checks if a logcat line from events (ivi_mode_broadcast) or main/system (ModeKeyDispatcher)
     * indicates a physical MAP button press, and returns true when 3 presses occur within 2.5 seconds.
     */
    public static boolean checkMapShortcutLine(String line, long nowMs) {
        if (line == null || line.isEmpty()) return false;
        // Ignore key-release lines so a single press (DOWN + UP) never counts twice
        if (line.contains("ACTION_UP")) return false;
        boolean matched = line.contains("KEYCODE_SHORTCUT_MAP")
                || line.contains("com.hkmc.intent.action.MAP_SHORTCUT")
                || line.contains("Map shortcut received");
        if (!matched) return false;

        synchronized (MAP_KEY_LOCK) {
            // Single physical press emits both KEYCODE_SHORTCUT_MAP and MAP_SHORTCUT ~40-80ms apart.
            // Debounce signals within 160ms so 1 physical press = 1 count.
            if (nowMs - lastMapKeySignalMs < 160L) {
                return false;
            }
            lastMapKeySignalMs = nowMs;

            if (nowMs - firstMapPressWindowMs > 2500L) {
                firstMapPressWindowMs = nowMs;
                mapPressCounter = 1;
            } else {
                mapPressCounter++;
            }

            if (mapPressCounter >= 3) {
                mapPressCounter = 0;
                firstMapPressWindowMs = 0L;
                return true;
            }
            return false;
        }
    }

    public static void runDaemon(final String installDir) throws Exception {
        setProcessArgV0(PROCESS_ARGV0);
        ensureRamTmpDir();
        final NavState navState = new NavState();
        final File dumpDir = new File(DUMP_DIR_PATH);
        if (!dumpDir.exists()) dumpDir.mkdirs();
        final File traceFile = new File(dumpDir, "tbt_live_trace.log");
        final File fullTraceFlag = new File(RAM_TMP_DIR, "carrotbridge_trace_full");
        navState.fullTrace = fullTraceFlag.isFile();
        final File statusFile = new File(STATUS_FILE_PATH);
        final File showUiTriggerFile = new File(SHOW_UI_TRIGGER_PATH);
        final File checkUpdateTriggerFile = new File(CHECK_UPDATE_TRIGGER_PATH);
        final File showUpdatePopupTriggerFile = new File(SHOW_UPDATE_POPUP_TRIGGER_PATH);

        System.out.println("[CarrotBridge] Starting daemon v" + BRIDGE_VERSION + " (installDir=" + installDir + ")");
        commaTxEnabled = loadCommaTxEnabledConfig(installDir);
        sectionAvgControlEnabled = loadSectionAvgControlConfig(installDir);
        bumpFallbackStartDistM = loadBumpFallbackDistConfig(installDir);
        enableMnsoftClusterLogging();
        StatusDashboardOverlay.init(installDir, navState);

        UpdatePopupInfo startupPopup = consumePendingUpdatePopup();
        if (startupPopup == null) {
            startupPopup = detectRecentOtaUpgradeForPopup(installDir, BRIDGE_VERSION, System.currentTimeMillis());
        }
        if (startupPopup != null) {
            markUpdatePopupShownInRam(BRIDGE_VERSION);
            StatusDashboardOverlay.showUpdatePopupDelayed(startupPopup, 1500L);
        }

        // 1. Thread: Listen on UDP 7705 for CarrotPilot broadcasts
        Thread udp7705Thread = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[4096];
                while (true) {
                    DatagramSocket sock = null;
                    try {
                        sock = new DatagramSocket(null);
                        sock.setReuseAddress(true);
                        sock.bind(new InetSocketAddress("0.0.0.0", CARROT_BROADCAST_PORT));
                        udp7705Bound = true;
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        while (true) {
                            pkt.setLength(buf.length);
                            sock.receive(pkt);
                            if (!commaTxEnabled) {
                                discoveredCarrotIp = "";
                                discoveredCarrotTimeMs = 0L;
                                continue;
                            }
                            String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), UTF8);
                            String senderIp = pkt.getAddress().getHostAddress();
                            // Revalidate new senders immediately, even during a network change.
                            WlanSnapshot network = latestNetwork;
                            List<WlanNetInfo> wlans = senderIp.equals(discoveredCarrotIp)
                                    && network.fresh(System.currentTimeMillis()) ? network.wlans : readAllWlanNetInfos();
                            if (isValidRemotePeerIp(senderIp, wlans)) {
                                discoveredCarrotIp = senderIp;
                                discoveredCarrotTimeMs = System.currentTimeMillis();
                            }
                            double vEgo = extractDoubleAfter(msg, "\"v_ego_kph\":");
                            if (vEgo >= 0.0 && vEgo < 300.0) {
                                carrotVEgoKph = vEgo;
                                synchronized (navState) {
                                    navState.posSpeedKph = vEgo;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        udp7705Bound = false;
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                    }
                    try { Thread.sleep(2000L); } catch (InterruptedException ignored) {}
                }
            }
        }, "Carrot7705Listener");
        udp7705Thread.setDaemon(true);
        udp7705Thread.start();

        // 2. Thread: Stream main/system logcat
        Thread logcatThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    Process proc = null;
                    try {
                        long streamStartMs = System.currentTimeMillis();
                        proc = new ProcessBuilder(
                                "/system/bin/logcat", "-v", "brief",
                                "ClusterService:D", "NavigationCluster:D", "Java_Layer:I", "BrdCast:D", "ModeKeyDispatcher:V", "MicomPowerService:D", "*:S"
                        ).redirectErrorStream(true).start();
                        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), UTF8));
                        String line;
                        while ((line = br.readLine()) != null) {
                            long nowMs = System.currentTimeMillis();
                            if (nowMs - streamStartMs > 600L) {
                                if (checkMapShortcutLine(line, nowMs)) {
                                    System.out.println("[CarrotBridge] MAP 3-press detected via ModeKeyDispatcher -> toggling Status Dashboard");
                                    StatusDashboardOverlay.toggle();
                                } else if (isWarmWakeNaviOnLine(line) && (nowMs - lastWarmWakeUpdateMs) > 60000L && !navState.isGuidanceActive()) {
                                    lastWarmWakeUpdateMs = nowMs;
                                    System.out.println("[CarrotBridge] Warm Wakeup / ACC ON detected -> running one-time GitHub Auto-Update check");
                                    triggerBackgroundAutoUpdate(installDir, 8000L, false);
                                }
                            }
                            // Power and key events are consumed above. They carry no cluster navigation fields.
                            if (!line.startsWith("MicomPowerService(", 2) && !line.startsWith("ModeKeyDispatcher(", 2)) {
                                parseLogcatLine(line, navState, traceFile, nowMs);
                            }
                        }
                        if (System.currentTimeMillis() - streamStartMs >= 1000L) continue;
                    } catch (Exception ignored) {
                    } finally {
                        if (proc != null) try { proc.destroy(); } catch (Exception ignored) {}
                    }
                    // A failed logcat can exit with EOF instead of throwing. Avoid a respawn loop.
                    try { Thread.sleep(1000L); } catch (InterruptedException ignored) {}
                }
            }
        }, "LogcatReader");
        logcatThread.setDaemon(true);
        logcatThread.start();

        // 2b. Thread: Stream events logcat (ivi_mode_broadcast) for instant MAP button 3-press detection
        Thread eventsLogcatThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    Process proc = null;
                    try {
                        long streamStartMs = System.currentTimeMillis();
                        proc = new ProcessBuilder(
                                "/system/bin/logcat", "-b", "events", "-v", "brief"
                        ).redirectErrorStream(true).start();
                        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), UTF8));
                        String line;
                        while ((line = br.readLine()) != null) {
                            long nowMs = System.currentTimeMillis();
                            // Ignore historical buffered lines dumped during the first 600ms of stream start
                            if (nowMs - streamStartMs < 600L) {
                                continue;
                            }
                            if (checkMapShortcutLine(line, nowMs)) {
                                System.out.println("[CarrotBridge] MAP 3-press detected via ivi_mode_broadcast -> toggling Status Dashboard");
                                StatusDashboardOverlay.toggle();
                            }
                        }
                        if (System.currentTimeMillis() - streamStartMs >= 1500L) continue;
                    } catch (Exception ignored) {
                    } finally {
                        if (proc != null) try { proc.destroy(); } catch (Exception ignored) {}
                    }
                    try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
                }
            }
        }, "MapButtonEventsReader");
        eventsLogcatThread.setDaemon(true);
        eventsLogcatThread.start();

        // 3. Poll the same service dumps via Binder or the original dumpsys commands.
        Thread dumpsysThread = new Thread(new Runnable() {
            @Override
            public void run() {
                ServiceDumpReader cluster = new ServiceDumpReader(ServiceDumpReader.CLUSTER, 150);
                ServiceDumpReader location = new ServiceDumpReader(ServiceDumpReader.LOCATION, 120);
                long lastEngWakeMs = System.currentTimeMillis();
                long lastDumpTraceMs = 0L;
                String lastSavedDump = "";
                while (true) {
                    try {
                        long now = System.currentTimeMillis();
                        navState.fullTrace = fullTraceFlag.isFile();
                        if (needsClusterWake(now, lastEngWakeMs, navState.lastMnsoftLogMs)) {
                            enableMnsoftClusterLogging();
                            lastEngWakeMs = now;
                        }
                        String out = cluster.read(now);
                        if (!out.isEmpty()) {
                            parseDumpsysCluster(out, navState);
                            boolean guiding = navState.isGuidanceActive();
                            if (guiding && traceSampleDue(navState.fullTrace, now, lastDumpTraceMs)
                                    && !out.equals(lastSavedDump)) {
                                lastSavedDump = out;
                                lastDumpTraceMs = now;
                                appendTraceLine(traceFile, "DUMPSYS_SNAPSHOT:\n" + out);
                            } else if (!guiding) {
                                lastSavedDump = "";
                                lastDumpTraceMs = 0L;
                            }
                        }
                        pollNaviStickyBroadcasts(navState, traceFile);
                        long locDirectAgeMs;
                        synchronized (navState) {
                            locDirectAgeMs = now - navState.lastDirectLocMs;
                        }
                        if (locDirectAgeMs > 1500L) {
                            String locOut = location.read(now);
                            if (!locOut.isEmpty()) {
                                parseDumpsysLocation(locOut, navState, readSystemElapsedNs(), now, traceFile);
                            }
                        }
                        long sleepMs = navState.isGuidanceActive() ? 500L : 1500L;
                        Thread.sleep(sleepMs);
                    } catch (Exception e) {
                        try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }, "DumpsysPoller");
        dumpsysThread.setDaemon(true);
        dumpsysThread.start();

        // 3b. Route Sync Manager: Query keyless OSRM & push polyline over TCP 7709
        RouteSyncManager.start(navState, traceFile);

        // 3c. One-shot HMG-API panel auto-install check (handles v1.3.5->v1.3.6 mid-trip OTA & fresh USB installs)
        if (isHmgApiInstalled() && !isHmgApiPanelModInstalled()) {
            Thread panelCheckThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try { Thread.sleep(8000L); } catch (InterruptedException ignored) {}
                    if (isHmgApiInstalled() && !isHmgApiPanelModInstalled()) {
                        triggerBackgroundAutoUpdate(installDir, 0L, false);
                    }
                }
            }, "HmgApiPanelStartupCheck");
            panelCheckThread.setDaemon(true);
            panelCheckThread.start();
        }

        // 3d. Comma Web (port 7000) AutoNaviSpeedSafetyFactor background sync for section average release
        Thread commaParamsThread = new Thread(new Runnable() {
            @Override
            public void run() {
                long lastAttemptMs = 0L;
                String lastAttemptIp = "";
                while (true) {
                    try {
                        long now = System.currentTimeMillis();
                        String ip = discoveredCarrotIp;
                        long seenMs = discoveredCarrotTimeMs;
                        if (commaTxEnabled && ip != null && !ip.isEmpty() && (now - seenMs) < 30000L) {
                            boolean ipChanged = !ip.equals(lastAttemptIp);
                            long minInterval = commaSafetyFactorSynced ? 30000L : 15000L;
                            if (ipChanged || (now - lastAttemptMs) >= minInterval) {
                                lastAttemptIp = ip;
                                lastAttemptMs = now;
                                String body = fetchHttpBodyOnLan(
                                        ip,
                                        CARROT_WEB_HTTP_PORT,
                                        "/api/params_bulk?names=AutoNaviSpeedSafetyFactor",
                                        1500,
                                        2000);
                                int parsedPct = parseAutoNaviSpeedSafetyFactorPct(body);
                                if (parsedPct > 0) {
                                    commaSafetyFactorPct = parsedPct;
                                    commaSafetyFactorSynced = true;
                                    commaSafetyFactorSyncMs = now;
                                    commaSafetyFactorSourceIp = ip;
                                } else if (!ip.equals(commaSafetyFactorSourceIp)) {
                                    commaSafetyFactorPct = SAFETY_FACTOR_DEFAULT_PCT;
                                    commaSafetyFactorSynced = false;
                                }
                            }
                        }
                        Thread.sleep(2000L);
                    } catch (Throwable ignored) {
                        try { Thread.sleep(5000L); } catch (InterruptedException ignored2) {}
                    }
                }
            }
        }, "CommaParamsPoller");
        commaParamsThread.setDaemon(true);
        commaParamsThread.start();

        // 4. Main Loop: Send UDP 7706 packets at 5Hz (every 200ms)
        DatagramSocket txSock = new DatagramSocket();
        txSock.setBroadcast(true);
        long lastLocationPollMs = 0L;
        long lastStatusWriteMs = 0L;
        long lastTxTraceMs = 0L;
        long lastPanelCheckMs = 0L;
        long lastPanelBroadcastMs = 0L;
        String lastPanelSig = "";

        while (true) {
            long now = System.currentTimeMillis();
            if (showUiTriggerFile.exists()) {
                showUiTriggerFile.delete();
                StatusDashboardOverlay.show();
            }
            if (showUpdatePopupTriggerFile.exists()) {
                showUpdatePopupTriggerFile.delete();
                StatusDashboardOverlay.showUpdatePopup(loadInstalledPopupPreview(installDir, BRIDGE_VERSION));
            }
            if (checkUpdateTriggerFile.exists()) {
                checkUpdateTriggerFile.delete();
                triggerBackgroundAutoUpdate(installDir, 0L, false);
            }

            if (now - lastLocationPollMs >= 500L) {
                lastLocationPollMs = now;
                pollAndroidLocationManager(navState, traceFile);
            }

            WlanSnapshot network = latestNetwork;
            if (network.scanMs == 0L || now < network.scanMs || now - network.scanMs > 2500L) {
                network = collectWlanSnapshot(now);
                latestNetwork = network;
            }
            List<WlanNetInfo> wlanInfos = network.wlans;
            Set<String> arpPeers = network.peers;

            CarrotPacket pkt = buildCarrotPacket(navState);
            latestSentPacket = pkt;
            String json = pkt.toJson();

            Set<String> targets = new LinkedHashSet<String>();
            if (commaTxEnabled) {
                byte[] payload = json.getBytes(UTF8);
                if (!discoveredCarrotIp.isEmpty() && (now - discoveredCarrotTimeMs) < 30000L) {
                    targets.add(discoveredCarrotIp);
                }
                targets.addAll(arpPeers);
                if (targets.isEmpty() || (pkt.carrotIndex % 5 == 0)) {
                    if (wlanInfos.isEmpty()) {
                        targets.add("192.168.0.255");
                    } else {
                        for (WlanNetInfo w : wlanInfos) {
                            if (w != null && !w.broadcastIp.isEmpty()) {
                                targets.add(w.broadcastIp);
                            }
                        }
                    }
                }
                latestTargetsStr = targets.toString();

                for (String ip : targets) {
                    try {
                        InetAddress addr = InetAddress.getByName(ip);
                        DatagramPacket dp = new DatagramPacket(payload, payload.length, addr, CARROT_TARGET_PORT);
                        txSock.send(dp);
                    } catch (Exception ignored) {
                    }
                }
            } else {
                discoveredCarrotIp = "";
                discoveredCarrotTimeMs = 0L;
                latestTargetsStr = "[전송 중지됨 (OFF)]";
            }

            boolean statusNeedDisk = (now - lastStatusWriteMs > 2000L);
            if (statusNeedDisk || (now - lastPanelCheckMs >= 1000L)) {
                lastPanelCheckMs = now;
                PanelSnapshot panelSnap = buildPanelSnapshot(navState, installDir, network, now);
                String sig = panelSnap.signature();
                boolean changed = !sig.equals(lastPanelSig);
                if (statusNeedDisk || changed) {
                    lastStatusWriteMs = now;
                    writeStatusFile(statusFile, navState, json, targets, panelSnap);
                    if (statusNeedDisk && traceSampleDue(navState.fullTrace, now, lastTxTraceMs)
                            && navState.isGuidanceActive()) {
                        lastTxTraceMs = now;
                        appendTraceLine(traceFile, "TX7706: " + json);
                    }
                }
                if (changed || (now - lastPanelBroadcastMs) >= 15000L) {
                    lastPanelSig = sig;
                    lastPanelBroadcastMs = now;
                    StatusDashboardOverlay.notifyPanelWidget(panelSnap);
                }
            }

            Thread.sleep(200L);
        }
    }

    public static final class WlanNetInfo {
        public final String ifaceName;
        public final String localIp;
        public final String broadcastIp;

        public WlanNetInfo(String localIp, String broadcastIp) {
            this("wlan0", localIp, broadcastIp);
        }

        public WlanNetInfo(String ifaceName, String localIp, String broadcastIp) {
            this.ifaceName = (ifaceName == null || ifaceName.isEmpty()) ? "wlan0" : ifaceName;
            this.localIp = localIp == null ? "" : localIp;
            this.broadcastIp = (broadcastIp == null || broadcastIp.isEmpty()) ? "192.168.0.255" : broadcastIp;
        }
    }

    public static boolean isSupportedWlanIfaceName(String name) {
        if (name == null || name.isEmpty()) return false;
        return "wlan0".equals(name) || "wlan1".equals(name) || name.startsWith("rtwlan");
    }

    public static boolean isUsbWlanIfaceName(String name) {
        return name != null && (name.startsWith("rtwlan") || "wlan1".equals(name));
    }

    private static int wlanIfaceSortRank(String name) {
        if ("wlan0".equals(name)) return 0;
        if (name != null && name.startsWith("rtwlan")) return 1;
        if ("wlan1".equals(name)) return 2;
        return 3;
    }

    private static boolean sameIpv4Prefix24(String a, String b) {
        if (a == null || b == null) return false;
        int da = a.lastIndexOf('.');
        int db = b.lastIndexOf('.');
        if (da <= 0 || db <= 0) return false;
        return da == db && a.regionMatches(0, b, 0, da + 1);
    }

    public static String computeIpv4Broadcast(String ipv4, int prefixLen) {
        if (ipv4 == null || ipv4.isEmpty() || prefixLen <= 0 || prefixLen >= 32) return "";
        String[] parts = ipv4.trim().split("\\.");
        if (parts.length != 4) return "";
        int ip = 0;
        for (int i = 0; i < 4; i++) {
            int oct = parseIntSafe(parts[i], -1);
            if (oct < 0 || oct > 255) return "";
            ip = (ip << 8) | oct;
        }
        int mask = (int) (0xFFFFFFFFL << (32 - prefixLen));
        int bcast = ip | ~mask;
        return ((bcast >>> 24) & 0xFF) + "."
                + ((bcast >>> 16) & 0xFF) + "."
                + ((bcast >>> 8) & 0xFF) + "."
                + (bcast & 0xFF);
    }

    public static boolean isValidRemotePeerIp(String peerIp, String localWlanIp) {
        if (peerIp == null || peerIp.isEmpty()) return false;
        if (peerIp.startsWith("127.") || "0.0.0.0".equals(peerIp) || "255.255.255.255".equals(peerIp)) {
            return false;
        }
        if (localWlanIp != null && !localWlanIp.isEmpty()) {
            return !peerIp.equals(localWlanIp);
        }
        return !"192.168.0.1".equals(peerIp);
    }

    public static boolean isValidRemotePeerIp(String peerIp, List<WlanNetInfo> wlans) {
        if (peerIp == null || peerIp.isEmpty()) return false;
        if (peerIp.startsWith("127.") || "0.0.0.0".equals(peerIp) || "255.255.255.255".equals(peerIp)) {
            return false;
        }
        if (wlans == null || wlans.isEmpty()) {
            return !"192.168.0.1".equals(peerIp);
        }
        for (WlanNetInfo w : wlans) {
            if (w == null) continue;
            if (!w.localIp.isEmpty() && peerIp.equals(w.localIp)) return false;
            if (!w.broadcastIp.isEmpty() && peerIp.equals(w.broadcastIp)) return false;
        }
        return true;
    }

    private static WlanNetInfo extractWlanNetInfo(NetworkInterface ni) {
        if (ni == null) return null;
        String name = ni.getName();
        try {
            List<InterfaceAddress> ifAddrs = ni.getInterfaceAddresses();
            if (ifAddrs != null) {
                for (InterfaceAddress ia : ifAddrs) {
                    if (ia == null) continue;
                    InetAddress a = ia.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        String bcast = "";
                        InetAddress ba = ia.getBroadcast();
                        if (ba instanceof Inet4Address) {
                            bcast = ba.getHostAddress();
                        }
                        if (bcast == null || bcast.isEmpty() || "0.0.0.0".equals(bcast)) {
                            bcast = computeIpv4Broadcast(ip, ia.getNetworkPrefixLength());
                        }
                        if (bcast.isEmpty()) {
                            bcast = computeIpv4Broadcast(ip, 24);
                        }
                        return new WlanNetInfo(name, ip, bcast);
                    }
                }
            }
            java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                    String ip = a.getHostAddress();
                    return new WlanNetInfo(name, ip, computeIpv4Broadcast(ip, 24));
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static List<WlanNetInfo> readAllWlanNetInfos() {
        List<WlanNetInfo> out = new ArrayList<WlanNetInfo>();
        Set<String> seen = new LinkedHashSet<String>();
        try {
            java.util.Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (ni == null) continue;
                String name = ni.getName();
                if (!isSupportedWlanIfaceName(name) || !seen.add(name)) continue;
                WlanNetInfo info = extractWlanNetInfo(ni);
                if (info != null && !info.localIp.isEmpty()) {
                    out.add(info);
                }
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            String[] candidates = new String[]{"wlan0", "rtwlan0", "rtwlan1", "wlan1"};
            for (String cand : candidates) {
                if (!seen.add(cand)) continue;
                try {
                    WlanNetInfo info = extractWlanNetInfo(NetworkInterface.getByName(cand));
                    if (info != null && !info.localIp.isEmpty()) {
                        out.add(info);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (out.size() > 1) {
            Collections.sort(out, new java.util.Comparator<WlanNetInfo>() {
                @Override
                public int compare(WlanNetInfo a, WlanNetInfo b) {
                    int ra = wlanIfaceSortRank(a.ifaceName);
                    int rb = wlanIfaceSortRank(b.ifaceName);
                    if (ra != rb) return ra < rb ? -1 : 1;
                    return a.ifaceName.compareTo(b.ifaceName);
                }
            });
        }
        return out;
    }

    public static WlanNetInfo selectPrimaryWlanNetInfo(List<WlanNetInfo> infos, String peerIp) {
        if (infos == null || infos.isEmpty()) {
            return new WlanNetInfo("wlan0", "", "192.168.0.255");
        }
        if (peerIp != null && !peerIp.isEmpty()) {
            for (WlanNetInfo w : infos) {
                if (w != null && !w.localIp.isEmpty() && sameIpv4Prefix24(peerIp, w.localIp)) {
                    return w;
                }
            }
        }
        return infos.get(0);
    }

    public static WlanNetInfo readWlanNetInfo() {
        return readWlanNetInfo(discoveredCarrotIp);
    }

    public static WlanNetInfo readWlanNetInfo(String preferredPeerIp) {
        return selectPrimaryWlanNetInfo(readAllWlanNetInfos(), preferredPeerIp);
    }

    // Published as one unit by the transmitter. No other thread mutates the interface or peer lists.
    static final class WlanSnapshot {
        final long scanMs;
        final List<WlanNetInfo> wlans;
        final Set<String> peers;
        final boolean scanOk;

        WlanSnapshot(long scanMs, List<WlanNetInfo> wlans, Set<String> peers) {
            this.scanMs = scanMs;
            this.wlans = Collections.unmodifiableList(wlans);
            this.peers = peers == null ? Collections.<String>emptySet() : Collections.unmodifiableSet(peers);
            scanOk = peers != null && !wlans.isEmpty();
        }

        boolean fresh(long nowMs) {
            return scanOk && nowMs >= scanMs && nowMs - scanMs < 3500L;
        }
    }

    private static WlanSnapshot collectWlanSnapshot(long nowMs) {
        List<WlanNetInfo> wlans = readAllWlanNetInfos();
        return new WlanSnapshot(nowMs, wlans, scanWlanArpPeers(wlans));
    }

    static Set<String> parseWlanArpPeers(List<String> arpLines, List<WlanNetInfo> wlans) {
        Set<String> peers = new LinkedHashSet<String>();
        if (arpLines == null || arpLines.isEmpty()) return null;
        boolean complete = arpLines.get(0) != null && arpLines.get(0).startsWith("IP address");
        for (String line : arpLines) {
            if (line == null || line.startsWith("IP address")) continue;
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 6) {
                String ip = parts[0];
                String flags = parts[2];
                String dev = parts[5];
                if (isSupportedWlanIfaceName(dev) && !"0x0".equals(flags)
                        && isValidRemotePeerIp(ip, wlans)) {
                    peers.add(ip);
                }
            } else {
                complete = false;
            }
        }
        // Preserve usable peers on a nonstandard table, but never report a failed scan as empty.
        return complete || !peers.isEmpty() ? peers : null;
    }

    private static Set<String> scanWlanArpPeers(List<WlanNetInfo> wlans) {
        File arp = new File("/proc/net/arp");
        List<String> lines = new ArrayList<String>();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(arp), UTF8));
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) {}
        }
        return parseWlanArpPeers(lines, wlans);
    }

    /** Snapshot of the "연결" (Connection) card shared by the full dashboard and HMG-API split-screen widget. */
    public static final class PanelSnapshot {
        public boolean txOn;
        public boolean commaAlive;
        public boolean apMode;
        public boolean radioOn;
        public boolean hotspotPaused;
        public String commaIp = "";
        public String wlanIface = "";
        public String wlanIp = "";
        public int routePts;
        public int commaTone;
        public int gpsState;
        public int gpsTone;
        public int radioTone;
        public String commaValue = "";
        public String commaSub = "";
        public String gpsValue = "";
        public String gpsSub = "";
        public int gpsMeterPct;
        public String radioIcon = "hotspot";
        public String radioValue = "";
        public String radioSub = "";
        public long timestampMs;

        public String signature() {
            return commaTone + "|" + commaValue + "|" + commaSub + "|"
                    + gpsTone + "|" + gpsValue + "|" + gpsSub + "|" + gpsMeterPct + "|"
                    + radioTone + "|" + radioIcon + "|" + wlanIface + "|" + radioValue + "|" + radioSub;
        }
    }

    public static PanelSnapshot buildPanelSnapshot(NavState st, String installDir, int arpPeerCount, long nowMs) {
        return buildPanelSnapshot(st, installDir, arpPeerCount, nowMs, readWlanNetInfo(discoveredCarrotIp));
    }

    private static PanelSnapshot buildPanelSnapshot(NavState st, String installDir, WlanSnapshot network, long nowMs) {
        return buildPanelSnapshot(st, installDir, network.peers.size(), nowMs,
                selectPrimaryWlanNetInfo(network.wlans, discoveredCarrotIp));
    }

    private static PanelSnapshot buildPanelSnapshot(NavState st, String installDir, int arpPeerCount,
                                                    long nowMs, WlanNetInfo primaryWlan) {
        String ip = primaryWlan.localIp;
        boolean apMode = StatusDashboardOverlay.isSoftApMode(primaryWlan);
        String bootMode = StatusDashboardOverlay.currentBootWirelessMode(installDir);
        boolean hotspotPaused = new File(HOTSPOT_PAUSE_FILE_PATH).isFile() && "ap".equals(bootMode);
        return buildPanelSnapshot(
                st, nowMs, commaTxEnabled, discoveredCarrotIp, discoveredCarrotTimeMs,
                carrotVEgoKph, latestRoutePointsCount, primaryWlan.ifaceName, ip, apMode, arpPeerCount, hotspotPaused);
    }

    public static PanelSnapshot buildPanelSnapshot(NavState st, long nowMs,
                                                   boolean txOn, String commaIpRaw, long commaSeenMs,
                                                   double egoKph, int routePts,
                                                   String wlanIpRaw, boolean apMode, int arpPeerCount,
                                                   boolean hotspotPaused) {
        return buildPanelSnapshot(
                st, nowMs, txOn, commaIpRaw, commaSeenMs, egoKph, routePts,
                "wlan0", wlanIpRaw, apMode, arpPeerCount, hotspotPaused);
    }

    public static PanelSnapshot buildPanelSnapshot(NavState st, long nowMs,
                                                   boolean txOn, String commaIpRaw, long commaSeenMs,
                                                   double egoKph, int routePts,
                                                   String wlanIfaceRaw, String wlanIpRaw, boolean apMode, int arpPeerCount,
                                                   boolean hotspotPaused) {
        PanelSnapshot p = new PanelSnapshot();
        String commaIp = commaIpRaw == null ? "" : commaIpRaw;
        String iface = (wlanIfaceRaw == null || wlanIfaceRaw.isEmpty()) ? "wlan0" : wlanIfaceRaw;
        String ip = wlanIpRaw == null ? "" : wlanIpRaw;
        boolean usbWifi = isUsbWlanIfaceName(iface);
        boolean commaAlive = txOn && !commaIp.isEmpty() && nowMs >= commaSeenMs && (nowMs - commaSeenMs) < 30000L;
        int commaTone = !txOn ? StatusDashboardOverlay.TONE_OFF
                : (commaAlive ? StatusDashboardOverlay.TONE_OK : StatusDashboardOverlay.TONE_WARN);
        int gpsState = getGpsStatusState(st, nowMs);
        int gpsTone = gpsState == 2 ? StatusDashboardOverlay.TONE_OK
                : (gpsState == 1 ? StatusDashboardOverlay.TONE_INFO : StatusDashboardOverlay.TONE_WARN);
        boolean radioOn = apMode || !ip.isEmpty();
        String radioIcon = apMode ? "hotspot" : "wifi";
        int radioTone = radioOn ? StatusDashboardOverlay.TONE_INFO : StatusDashboardOverlay.TONE_OFF;

        p.txOn = txOn;
        p.commaAlive = commaAlive;
        p.apMode = apMode;
        p.radioOn = radioOn;
        p.hotspotPaused = hotspotPaused;
        p.commaIp = commaIp;
        p.wlanIface = iface;
        p.wlanIp = ip;
        p.routePts = routePts;
        p.commaTone = commaTone;
        p.gpsState = gpsState;
        p.gpsTone = gpsTone;
        p.radioTone = radioTone;
        p.timestampMs = nowMs;

        p.commaValue = !txOn ? "전송 꺼짐" : (commaAlive ? "연결됨" : "찾는 중");
        if (!txOn) {
            p.commaSub = "설정 탭에서 다시 켤 수 있습니다";
        } else if (commaAlive) {
            p.commaSub = commaIp + " · " + String.format(Locale.US, "%.0f", egoKph) + " km/h"
                    + (routePts > 0 ? " · 경로 " + routePts + "pt" : "");
        } else {
            p.commaSub = commaIp.isEmpty() ? "같은 네트워크에 연결되면 자동으로 찾습니다" : commaIp + " (대기 중)";
        }

        p.gpsValue = formatGpsTileValue(st, nowMs);
        p.gpsSub = formatGpsTileSub(st, nowMs);
        p.gpsMeterPct = gpsSatMeterPct(st, nowMs);

        p.radioIcon = radioIcon;
        if (usbWifi) {
            p.radioValue = apMode ? "USB 핫스팟" : (ip.isEmpty() ? "꺼짐" : "USB WiFi");
        } else {
            p.radioValue = apMode ? "핫스팟(AP)" : (ip.isEmpty() ? "꺼짐" : "WiFi(Client)");
        }
        String radioDetail;
        if (apMode) {
            radioDetail = (ip.isEmpty() ? "" : ip + " · ") + "접속 기기 " + Math.max(0, arpPeerCount) + "대";
        } else if (!ip.isEmpty()) {
            radioDetail = ip;
        } else {
            radioDetail = "무선 연결 없음";
        }
        if (hotspotPaused) {
            radioDetail += " · 핫스팟 자동 유지 일시중지";
        }
        p.radioSub = radioDetail;
        return p;
    }

    static String buildStatusJsonString(NavState st, String lastPacketJson, Set<String> targets, PanelSnapshot panel) {
        long nowMs = System.currentTimeMillis();
        if (panel == null) {
            panel = buildPanelSnapshot(st, "/data/nemesis/apps/carrotnavi.bridge", 0, nowMs);
        }
        String safeRouteStatus = escapeJson(latestRouteStatus == null ? "idle" : latestRouteStatus);
        String safeGpsStatus = escapeJson(formatGpsChipText(st, nowMs));
        int satUsed = -1;
        int satInView = -1;
        if (st != null) {
            synchronized (st) {
                if (isSatFreshLocked(st, nowMs)) {
                    satUsed = st.gpsSatUsed;
                    satInView = st.gpsSatInView;
                }
            }
        }
        StringBuilder sb = new StringBuilder(1400);
        sb.append("{\n");
        sb.append("  \"bridgeVersion\": \"").append(BRIDGE_VERSION).append("\",\n");
        sb.append("  \"timestampMs\": ").append(nowMs).append(",\n");
        // Optional hints for local readers only. A failed scan must not advertise an empty table.
        WlanSnapshot network = latestNetwork;
        sb.append("  \"udp7705Ready\": ").append(udp7705Bound && panel.txOn).append(",\n");
        if (network.fresh(nowMs)) {
            sb.append("  \"arpScanMs\": ").append(network.scanMs).append(",\n");
            sb.append("  \"arpPeerCount\": ").append(network.peers.size()).append(",\n");
        }
        sb.append("  \"discoveredCarrotIp\": \"").append(escapeJson(discoveredCarrotIp)).append("\",\n");
        sb.append("  \"targets\": \"").append(escapeJson(targets == null ? "[]" : targets.toString())).append("\",\n");
        sb.append("  \"routePoints\": ").append(latestRoutePointsCount).append(",\n");
        sb.append("  \"routeStatus\": \"").append(safeRouteStatus).append("\",\n");
        sb.append("  \"gpsStatus\": \"").append(safeGpsStatus).append("\",\n");
        sb.append("  \"gpsSatUsed\": ").append(satUsed).append(",\n");
        sb.append("  \"gpsSatInView\": ").append(satInView).append(",\n");
        sb.append("  \"commaTxEnabled\": ").append(panel.txOn).append(",\n");
        sb.append("  \"sectionAvgControlEnabled\": ").append(sectionAvgControlEnabled).append(",\n");
        sb.append("  \"bumpFallbackStartDistM\": ").append(bumpFallbackStartDistM).append(",\n");
        sb.append("  \"commaSafetyFactorPct\": ").append(commaSafetyFactorPct).append(",\n");
        sb.append("  \"commaSafetyFactorSynced\": ").append(commaSafetyFactorSynced).append(",\n");
        sb.append("  \"commaAlive\": ").append(panel.commaAlive).append(",\n");
        sb.append("  \"commaTone\": ").append(panel.commaTone).append(",\n");
        sb.append("  \"commaValue\": \"").append(escapeJson(panel.commaValue)).append("\",\n");
        sb.append("  \"commaSub\": \"").append(escapeJson(panel.commaSub)).append("\",\n");
        sb.append("  \"gpsTone\": ").append(panel.gpsTone).append(",\n");
        sb.append("  \"gpsTileValue\": \"").append(escapeJson(panel.gpsValue)).append("\",\n");
        sb.append("  \"gpsTileSub\": \"").append(escapeJson(panel.gpsSub)).append("\",\n");
        sb.append("  \"gpsMeterPct\": ").append(panel.gpsMeterPct).append(",\n");
        sb.append("  \"radioTone\": ").append(panel.radioTone).append(",\n");
        sb.append("  \"radioIcon\": \"").append(escapeJson(panel.radioIcon)).append("\",\n");
        sb.append("  \"radioValue\": \"").append(escapeJson(panel.radioValue)).append("\",\n");
        sb.append("  \"radioSub\": \"").append(escapeJson(panel.radioSub)).append("\",\n");
        sb.append("  \"wlanIface\": \"").append(escapeJson(panel.wlanIface)).append("\",\n");
        sb.append("  \"wlanIp\": \"").append(escapeJson(panel.wlanIp)).append("\",\n");
        sb.append("  \"lastPacket\": ").append(lastPacketJson).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static void writeStatusFile(File statusFile, NavState st, String lastPacketJson, Set<String> targets) {
        writeStatusFile(statusFile, st, lastPacketJson, targets, null);
    }

    private static void writeStatusFile(File statusFile, NavState st, String lastPacketJson,
                                        Set<String> targets, PanelSnapshot panel) {
        try {
            String jsonText = buildStatusJsonString(st, lastPacketJson, targets, panel);
            writeBytesNoSync(statusFile, jsonText.getBytes(UTF8));
        } catch (Exception ignored) {
        }
    }

    // =========================================================================
    // GITHUB AUTO-UPDATER (UDP DNS 8.8.8.8 + TLS 1.2 SNI + SHA-256 VERIFICATION)
    // =========================================================================

    private static final String[] PUBLIC_DNS_SERVERS = new String[]{"8.8.8.8", "1.1.1.1"};
    private static final long DNS_CACHE_TTL_MS = 5L * 60L * 1000L;
    private static final ConcurrentHashMap<String, DnsCacheEntry> dnsCache = new ConcurrentHashMap<String, DnsCacheEntry>();

    private static final class DnsCacheEntry {
        final String ip;
        final long expiresAtMs;

        DnsCacheEntry(String ip, long expiresAtMs) {
            this.ip = ip;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static boolean isIpv4Literal(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            for (int i = 0; i < p.length(); i++) {
                if (p.charAt(i) < '0' || p.charAt(i) > '9') {
                    return false;
                }
            }
            int v = parseIntSafe(p, -1);
            if (v < 0 || v > 255) {
                return false;
            }
        }
        return true;
    }

    /**
     * Resolves a hostname via direct UDP DNS query to 8.8.8.8 / 1.1.1.1 (routed over rmnet0 Public LTE),
     * bypassing Android's system DNS which is trapped on rmnet1 (172.19.140.37 SKT internal DNS).
     */
    public static String resolveHostViaPublicDns(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        if (isIpv4Literal(host)) {
            return host;
        }
        long now = System.currentTimeMillis();
        DnsCacheEntry cached = dnsCache.get(host);
        if (cached != null && now < cached.expiresAtMs) {
            return cached.ip;
        }

        for (String dnsServer : PUBLIC_DNS_SERVERS) {
            DatagramSocket sock = null;
            try {
                byte[] query = buildDnsQueryPacket(host);
                sock = new DatagramSocket();
                sock.setSoTimeout(4000);
                DatagramPacket req = new DatagramPacket(query, query.length, InetAddress.getByName(dnsServer), 53);
                sock.send(req);

                byte[] respBuf = new byte[1024];
                DatagramPacket resp = new DatagramPacket(respBuf, respBuf.length);
                sock.receive(resp);
                String ip = parseDnsResponseA(respBuf, resp.getLength());
                if (ip != null && !ip.isEmpty()) {
                    dnsCache.put(host, new DnsCacheEntry(ip, now + DNS_CACHE_TTL_MS));
                    return ip;
                }
            } catch (Exception ignored) {
            } finally {
                if (sock != null) try { sock.close(); } catch (Exception ignored) {}
            }
        }
        // Hardcoded CDN/OSRM fallbacks if UDP 53 is transiently blocked
        if (host.contains("githubusercontent.com")) {
            return "185.199.108.133";
        }
        if (host.equals("github.com") || host.endsWith(".github.com")) {
            return "140.82.112.4";
        }
        if ("router.project-osrm.org".equals(host) || "routing.openstreetmap.de".equals(host)) {
            return "5.148.170.168";
        }
        return null;
    }

    public static byte[] buildDnsQueryPacket(String domain) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        // Transaction ID (0x1337), Flags (0x0100 standard query, recursion desired), QDCOUNT=1
        out.write(new byte[]{0x13, 0x37, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        String[] labels = domain.trim().split("\\.");
        for (String label : labels) {
            byte[] lb = label.getBytes(UTF8);
            out.write(lb.length & 0xFF);
            out.write(lb);
        }
        out.write(0x00); // end of QNAME
        out.write(new byte[]{0x00, 0x01, 0x00, 0x01}); // QTYPE=A (1), QCLASS=IN (1)
        return out.toByteArray();
    }

    public static String parseDnsResponseA(byte[] buf, int len) {
        if (len < 12) return null;
        int qdCount = ((buf[4] & 0xFF) << 8) | (buf[5] & 0xFF);
        int anCount = ((buf[6] & 0xFF) << 8) | (buf[7] & 0xFF);
        int pos = 12;
        for (int q = 0; q < qdCount; q++) {
            pos = skipDnsName(buf, len, pos);
            if (pos < 0 || pos + 4 > len) return null;
            pos += 4;
        }
        for (int a = 0; a < anCount; a++) {
            pos = skipDnsName(buf, len, pos);
            if (pos < 0 || pos + 10 > len) return null;
            int rtype = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            int rdlen = ((buf[pos + 8] & 0xFF) << 8) | (buf[pos + 9] & 0xFF);
            pos += 10;
            if (pos + rdlen > len) return null;
            if (rtype == 1 && rdlen == 4) {
                return (buf[pos] & 0xFF) + "." + (buf[pos + 1] & 0xFF) + "."
                        + (buf[pos + 2] & 0xFF) + "." + (buf[pos + 3] & 0xFF);
            }
            pos += rdlen;
        }
        return null;
    }

    private static int skipDnsName(byte[] buf, int len, int pos) {
        while (pos < len) {
            int b = buf[pos] & 0xFF;
            if (b == 0) return pos + 1;
            if ((b & 0xC0) == 0xC0) return pos + 2;
            pos += 1 + b;
        }
        return -1;
    }

    public static byte[] httpsDownloadWithTls12(String urlStr, int maxRedirects) throws Exception {
        if (urlStr == null || !urlStr.startsWith("https://")) {
            throw new IOException("Only https:// URLs are supported: " + urlStr);
        }
        return httpOrHttpsDownload(urlStr, maxRedirects, 10000, 15000);
    }

    public static byte[] httpOrHttpsDownload(String urlStr, int maxRedirects, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        String currentUrl = urlStr;
        for (int hop = 0; hop <= maxRedirects; hop++) {
            boolean isHttps = currentUrl != null && currentUrl.startsWith("https://");
            boolean isHttp = currentUrl != null && currentUrl.startsWith("http://");
            if (!isHttps && !isHttp) {
                throw new IOException("Unsupported URL scheme: " + currentUrl);
            }
            String schemePrefix = isHttps ? "https://" : "http://";
            int defaultPort = isHttps ? 443 : 80;

            String withoutScheme = currentUrl.substring(schemePrefix.length());
            int slashIdx = withoutScheme.indexOf('/');
            String hostPort = slashIdx >= 0 ? withoutScheme.substring(0, slashIdx) : withoutScheme;
            String path = slashIdx >= 0 ? withoutScheme.substring(slashIdx) : "/";
            String host = hostPort;
            int port = defaultPort;
            int colonIdx = hostPort.indexOf(':');
            if (colonIdx >= 0) {
                port = Integer.parseInt(hostPort.substring(colonIdx + 1));
                host = hostPort.substring(0, colonIdx);
            }
            String hostHeader = (port == defaultPort) ? host : (host + ":" + port);

            String ip = resolveHostViaPublicDns(host);
            if (ip == null || ip.isEmpty()) {
                throw new IOException("Failed to resolve host via Public DNS: " + host);
            }

            Socket rawSock = new Socket();
            SSLSocket sslSock = null;
            try {
                rawSock.connect(new InetSocketAddress(ip, port), connectTimeoutMs);
                rawSock.setSoTimeout(readTimeoutMs);

                Socket ioSock = rawSock;
                if (isHttps) {
                    SSLContext sc = SSLContext.getInstance("TLSv1.2");
                    TrustManager[] trustAll = new TrustManager[]{
                            new X509TrustManager() {
                                @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                                @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                            }
                    };
                    sc.init(null, trustAll, new SecureRandom());
                    SSLSocketFactory factory = sc.getSocketFactory();
                    sslSock = (SSLSocket) factory.createSocket(rawSock, host, port, true);
                    sslSock.setEnabledProtocols(new String[]{"TLSv1.2"});
                    try {
                        Method setHostname = sslSock.getClass().getMethod("setHostname", String.class);
                        setHostname.invoke(sslSock, host);
                    } catch (Exception ignored) {
                    }
                    sslSock.startHandshake();
                    ioSock = sslSock;
                }

                OutputStream out = ioSock.getOutputStream();
                String req = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + hostHeader + "\r\n"
                        + "User-Agent: HKG-CarrotBridge/" + BRIDGE_VERSION + "\r\n"
                        + "Accept: */*\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(req.getBytes(UTF8));
                out.flush();

                InputStream in = ioSock.getInputStream();
                String statusLine = readAsciiLine(in);
                if (statusLine == null) throw new IOException("Empty HTTP response from " + host);
                int statusCode = parseHttpStatus(statusLine);

                Map<String, String> headers = new LinkedHashMap<String, String>();
                while (true) {
                    String hline = readAsciiLine(in);
                    if (hline == null || hline.isEmpty()) break;
                    int c = hline.indexOf(':');
                    if (c > 0) {
                        headers.put(hline.substring(0, c).trim().toLowerCase(Locale.US), hline.substring(c + 1).trim());
                    }
                }

                if (statusCode == 301 || statusCode == 302 || statusCode == 303 || statusCode == 307 || statusCode == 308) {
                    String loc = headers.get("location");
                    if (loc == null || loc.isEmpty()) {
                        throw new IOException("HTTP redirect without Location header: " + statusLine);
                    }
                    if (loc.startsWith("/")) {
                        currentUrl = schemePrefix + hostHeader + loc;
                    } else {
                        currentUrl = loc;
                    }
                    continue;
                }
                if (statusCode != 200) {
                    throw new IOException("HTTP " + statusCode + " for " + currentUrl);
                }

                String te = headers.get("transfer-encoding");
                if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
                    return readChunkedBody(in);
                }
                String clStr = headers.get("content-length");
                if (clStr != null) {
                    int cl = parseIntSafe(clStr.trim(), -1);
                    if (cl >= 0 && cl <= 64 * 1024 * 1024) {
                        return readFixedBytes(in, cl);
                    }
                }
                return readAllBytes(in);
            } finally {
                if (sslSock != null) try { sslSock.close(); } catch (Exception ignored) {}
                try { rawSock.close(); } catch (Exception ignored) {}
            }
        }
        throw new IOException("Too many redirects for " + urlStr);
    }

    private static byte[] readFixedBytes(InputStream in, int length) throws IOException {
        if (length <= 0) {
            return new byte[0];
        }
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int r = in.read(buf, offset, length - offset);
            if (r < 0) {
                throw new IOException("Unexpected EOF waiting for " + length + " bytes (got " + offset + ")");
            }
            offset += r;
        }
        return buf;
    }

    // =========================================================================
    // OSRM KEYLESS ROUTE QUERY + POLYLINE5 + CARROT TCP 7709 SYNC
    // =========================================================================

    private static final String[] OSRM_BASE_URLS = new String[]{
            "http://router.project-osrm.org/route/v1/driving/",
            "http://routing.openstreetmap.de/routed-car/route/v1/driving/"
    };

    public static String buildOsrmDrivingUrl(
            String baseUrl,
            double startLat,
            double startLon,
            List<double[]> waypointsLonLat,
            double destLat,
            double destLon) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(baseUrl);
        if (!baseUrl.endsWith("/")) {
            sb.append('/');
        }
        sb.append(String.format(Locale.US, "%.6f,%.6f", startLon, startLat));
        if (waypointsLonLat != null) {
            for (double[] wp : waypointsLonLat) {
                if (wp != null && wp.length >= 2 && wp[0] != 0.0 && wp[1] != 0.0) {
                    sb.append(String.format(Locale.US, ";%.6f,%.6f", wp[0], wp[1]));
                }
            }
        }
        sb.append(String.format(Locale.US, ";%.6f,%.6f", destLon, destLat));
        sb.append("?overview=full&geometries=polyline&steps=false");
        return sb.toString();
    }

    public static String extractJsonStringUnescaped(String json, String key) {
        if (json == null || key == null || key.isEmpty()) {
            return "";
        }
        Pattern keyPat = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"");
        Matcher m = keyPat.matcher(json);
        if (!m.find()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int n = json.length();
        int i = m.end();
        while (i < n) {
            char c = json.charAt(i++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\' && i < n) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '\\': sb.append('\\'); break;
                    case '"': sb.append('"'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= n) {
                            try {
                                int code = Integer.parseInt(json.substring(i, i + 4), 16);
                                sb.append((char) code);
                                i += 4;
                            } catch (Exception ignored) {
                                sb.append('u');
                            }
                        } else {
                            sb.append('u');
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Decodes Google Encoded Polyline (1e5) into a list of (lon, lat) pairs. */
    public static List<double[]> decodePolyline5(String encoded) {
        List<double[]> pts = new ArrayList<double[]>();
        if (encoded == null || encoded.isEmpty()) {
            return pts;
        }
        int index = 0;
        int len = encoded.length();
        int lat = 0;
        int lng = 0;
        while (index < len) {
            int b;
            int shift = 0;
            int result = 0;
            do {
                if (index >= len) {
                    return pts;
                }
                b = encoded.charAt(index++) - 63;
                result |= (b & 0x1F) << shift;
                shift += 5;
            } while (b >= 0x20);
            int dlat = ((result & 1) != 0 ? ~(result >> 1) : (result >> 1));
            lat += dlat;

            shift = 0;
            result = 0;
            do {
                if (index >= len) {
                    return pts;
                }
                b = encoded.charAt(index++) - 63;
                result |= (b & 0x1F) << shift;
                shift += 5;
            } while (b >= 0x20);
            int dlng = ((result & 1) != 0 ? ~(result >> 1) : (result >> 1));
            lng += dlng;

            double latDeg = lat / 1e5;
            double lonDeg = lng / 1e5;
            if (Math.abs(latDeg) <= 90.0 && Math.abs(lonDeg) <= 180.0) {
                pts.add(new double[]{lonDeg, latDeg});
            }
        }
        return pts;
    }

    public static List<double[]> parseOsrmRoutePolyline(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        String code = extractJsonStringUnescaped(json, "code");
        if (!"Ok".equalsIgnoreCase(code.trim())) {
            return Collections.emptyList();
        }
        String geom = extractJsonStringUnescaped(json, "geometry");
        if (geom.isEmpty()) {
            return Collections.emptyList();
        }
        return decodePolyline5(geom);
    }

    public static List<double[]> limitRoutePoints(List<double[]> points, int maxPoints) {
        if (points == null || points.isEmpty() || maxPoints <= 0) {
            return Collections.emptyList();
        }
        int n = points.size();
        if (n <= maxPoints) {
            return new ArrayList<double[]>(points);
        }
        if (maxPoints == 1) {
            List<double[]> single = new ArrayList<double[]>(1);
            single.add(points.get(0));
            return single;
        }
        List<double[]> out = new ArrayList<double[]>(maxPoints);
        double step = (double) (n - 1) / (double) (maxPoints - 1);
        for (int i = 0; i < maxPoints - 1; i++) {
            int idx = (int) Math.round(i * step);
            if (idx >= n - 1) {
                idx = n - 2;
            }
            out.add(points.get(idx));
        }
        out.add(points.get(n - 1));
        return out;
    }

    /** Encodes route points as Carrot TCP 7709 payload: !I (N*8) + N * !ff (lon, lat), or 4 zero bytes to clear. */
    public static byte[] encodeCarrotRoutePayload(List<double[]> points) {
        if (points == null || points.isEmpty()) {
            return new byte[]{0, 0, 0, 0};
        }
        List<double[]> limited = limitRoutePoints(points, NAVI_ROUTE_MAX_POINTS);
        int n = limited.size();
        int dataBytes = n * 8;
        ByteBuffer buf = ByteBuffer.allocate(4 + dataBytes).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(dataBytes);
        for (int i = 0; i < n; i++) {
            double[] pt = limited.get(i);
            buf.putFloat((float) pt[0]);
            buf.putFloat((float) pt[1]);
        }
        return buf.array();
    }

    public static double minDistanceToPolylineMeters(double lat, double lon, List<double[]> polylineLonLat) {
        if (polylineLonLat == null || polylineLonLat.isEmpty()) {
            return Double.MAX_VALUE;
        }
        double cosLat = Math.cos(Math.toRadians(lat));
        double mPerDegLat = 111320.0;
        double mPerDegLon = 111320.0 * Math.max(0.1, cosLat);
        if (polylineLonLat.size() == 1) {
            double[] p0 = polylineLonLat.get(0);
            double dx = (p0[0] - lon) * mPerDegLon;
            double dy = (p0[1] - lat) * mPerDegLat;
            return Math.hypot(dx, dy);
        }
        double minDist = Double.MAX_VALUE;
        for (int i = 0; i < polylineLonLat.size() - 1; i++) {
            double[] a = polylineLonLat.get(i);
            double[] b = polylineLonLat.get(i + 1);
            double ax = (a[0] - lon) * mPerDegLon;
            double ay = (a[1] - lat) * mPerDegLat;
            double bx = (b[0] - lon) * mPerDegLon;
            double by = (b[1] - lat) * mPerDegLat;
            double dx = bx - ax;
            double dy = by - ay;
            double len2 = dx * dx + dy * dy;
            double t = len2 > 1e-9 ? Math.max(0.0, Math.min(1.0, -(ax * dx + ay * dy) / len2)) : 0.0;
            double px = ax + t * dx;
            double py = ay + t * dy;
            double d = Math.hypot(px, py);
            if (d < minDist) {
                minDist = d;
            }
        }
        return minDist;
    }

    private static double[] walkPolylineOffset(double[] xs, double[] ys, int startIdx, int dir, double targetDistM) {
        int n = xs.length;
        int cur = startIdx;
        double accum = 0.0;
        while (true) {
            int nxt = cur + dir;
            if (nxt < 0 || nxt >= n) {
                return new double[]{xs[cur], ys[cur]};
            }
            double segDx = xs[nxt] - xs[cur];
            double segDy = ys[nxt] - ys[cur];
            double segLen = Math.hypot(segDx, segDy);
            if (segLen > 1e-6 && accum + segLen >= targetDistM) {
                double rem = targetDistM - accum;
                double frac = Math.max(0.0, Math.min(1.0, rem / segLen));
                return new double[]{xs[cur] + segDx * frac, ys[cur] + segDy * frac};
            }
            accum += segLen;
            cur = nxt;
        }
    }

    /** Infers Carrot turn code (12/13/14/16/19) along the OSRM polyline at targetAheadMeters ahead of vehicle. */
    public static int inferTurnTypeAtDistanceFromPolyline(
            double curLat, double curLon, List<double[]> polylineLonLat, double targetAheadMeters) {
        if (polylineLonLat == null || polylineLonLat.size() < 3 || targetAheadMeters <= 10.0) {
            return -1;
        }
        int n = polylineLonLat.size();
        double cosLat = Math.cos(Math.toRadians(curLat));
        double mPerDegLat = 111320.0;
        double mPerDegLon = 111320.0 * Math.max(0.1, cosLat);

        double[] xs = new double[n];
        double[] ys = new double[n];
        double[] cumLen = new double[n];
        for (int i = 0; i < n; i++) {
            double[] p = polylineLonLat.get(i);
            xs[i] = (p[0] - curLon) * mPerDegLon;
            ys[i] = (p[1] - curLat) * mPerDegLat;
            if (i > 0) {
                cumLen[i] = cumLen[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
            }
        }

        double minDist = Double.MAX_VALUE;
        int bestSeg = 0;
        double bestT = 0.0;
        for (int i = 0; i < n - 1; i++) {
            double dx = xs[i + 1] - xs[i];
            double dy = ys[i + 1] - ys[i];
            double len2 = dx * dx + dy * dy;
            double t = len2 > 1e-9 ? Math.max(0.0, Math.min(1.0, -(xs[i] * dx + ys[i] * dy) / len2)) : 0.0;
            double px = xs[i] + t * dx;
            double py = ys[i] + t * dy;
            double d = Math.hypot(px, py);
            if (d < minDist) {
                minDist = d;
                bestSeg = i;
                bestT = t;
            }
        }
        if (minDist > 100.0) {
            return -1;
        }

        double startArc = cumLen[bestSeg] + bestT * (cumLen[bestSeg + 1] - cumLen[bestSeg]);
        double targetArc = startArc + targetAheadMeters;
        double bestAbsDeg = 0.0;
        double bestRightDeg = 0.0;
        for (int i = 1; i < n - 1; i++) {
            if (Math.abs(cumLen[i] - targetArc) > 80.0) {
                continue;
            }
            double[] pIn = walkPolylineOffset(xs, ys, i, -1, 35.0);
            double[] pOut = walkPolylineOffset(xs, ys, i, 1, 35.0);
            double inX = xs[i] - pIn[0];
            double inY = ys[i] - pIn[1];
            double outX = pOut[0] - xs[i];
            double outY = pOut[1] - ys[i];
            if (Math.hypot(inX, inY) < 8.0 || Math.hypot(outX, outY) < 8.0) {
                continue;
            }
            double dot = inX * outX + inY * outY;
            double cross = inX * outY - inY * outX;
            double rightDeg = -Math.toDegrees(Math.atan2(cross, dot));
            double absDeg = Math.abs(rightDeg);
            if (absDeg > bestAbsDeg) {
                bestAbsDeg = absDeg;
                bestRightDeg = rightDeg;
            }
        }

        if (bestAbsDeg >= 155.0) return 14;  // U-Turn
        if (bestRightDeg >= 115.0) return 19; // Sharp Right
        if (bestRightDeg >= 28.0) return 13;  // Right
        if (bestRightDeg <= -115.0) return 16;// Sharp Left
        if (bestRightDeg <= -28.0) return 12; // Left
        return -1;
    }

    public static boolean sendRouteToCommaTcp7709(String ip, byte[] payload, int connectTimeoutMs, int writeTimeoutMs) {
        return sendRouteToCommaTcp7709(ip, CARROT_ROUTE_TCP_PORT, payload, connectTimeoutMs, writeTimeoutMs);
    }

    public static boolean sendRouteToCommaTcp7709(String ip, int port, byte[] payload, int connectTimeoutMs, int writeTimeoutMs) {
        if (ip == null || ip.isEmpty() || port <= 0 || payload == null || payload.length < 4) {
            return false;
        }
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(ip, port), connectTimeoutMs);
            sock.setSoTimeout(writeTimeoutMs);
            OutputStream out = sock.getOutputStream();
            out.write(payload);
            out.flush();
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private static String pushRoutePayloadToTargets(byte[] payload) {
        long now = System.currentTimeMillis();
        List<String> candidates = new ArrayList<String>();
        String disc = discoveredCarrotIp;
        if (disc != null && !disc.isEmpty() && (now - discoveredCarrotTimeMs) < 30000L) {
            candidates.add(disc);
        }
        Set<String> peers = latestNetwork.peers;
        if (peers != null) {
            for (String p : peers) {
                if (p != null && !p.isEmpty() && !candidates.contains(p)) {
                    candidates.add(p);
                }
            }
        }
        for (String ip : candidates) {
            if (sendRouteToCommaTcp7709(ip, payload, 800, 2000)) {
                return ip;
            }
        }
        return null;
    }

    private static final class RouteSyncManager {
        private static final long LOOP_MS = 500L;
        private static final long TARGET_DEBOUNCE_MS = 1200L;
        private static final double OFF_ROUTE_DIST_M = 120.0;
        private static final long OFF_ROUTE_HOLD_MS = 5000L;
        private static final long REROUTE_COOLDOWN_MS = 20000L;
        private static final long KEEP_ALIVE_PUSH_MS = 30000L;
        private static final long PUSH_RETRY_INTERVAL_MS = 3000L;
        private static final long MIN_RETRY_BACKOFF_MS = 5000L;
        private static final long MAX_RETRY_BACKOFF_MS = 60000L;

        static void start(final NavState navState, final File traceFile) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    runLoop(navState, traceFile);
                }
            }, "RouteSyncManager");
            t.setDaemon(true);
            t.start();
        }

        private static void runLoop(NavState navState, File traceFile) {
            String pendingTargetKey = "";
            long targetChangedAtMs = 0L;
            String activeRouteKey = "";
            List<double[]> currentPolyline = Collections.emptyList();
            byte[] currentPayload = null;
            long lastOsrmQueryMs = 0L;
            int consecutiveFailures = 0;
            long nextAllowedRetryMs = 0L;
            long offRouteSinceMs = 0L;
            boolean clearSentForIdle = true;
            boolean pendingPush = false;
            String lastSyncedIp = "";
            long lastPushMs = 0L;
            long lastPushAttemptMs = 0L;

            while (true) {
                try {
                    long now = System.currentTimeMillis();
                    boolean txEnabled = commaTxEnabled;

                    boolean guiding;
                    double curLat;
                    double curLon;
                    boolean gpsValid;
                    double destLat;
                    double destLon;
                    List<double[]> activeWps;
                    boolean naviRerouting;
                    synchronized (navState) {
                        guiding = navState.isGuidanceActive() && navState.routeGuideState != 0;
                        curLat = navState.lat;
                        curLon = navState.lon;
                        gpsValid = Math.abs(curLat) > 0.1 && Math.abs(curLat) <= 90.0
                                && Math.abs(curLon) > 0.1 && Math.abs(curLon) <= 180.0
                                && navState.lastGpsFixMs > 0L
                                && (now - navState.lastGpsFixMs) <= 30000L;
                        destLat = navState.destLat;
                        destLon = navState.destLon;
                        activeWps = navState.getActiveWaypointsLocked();
                        naviRerouting = (navState.offRouteStatus == 1 || navState.displayTypeCode == 10);
                    }

                    boolean hasDest = Math.abs(destLat) > 0.1 && Math.abs(destLon) > 0.1;
                    if (!txEnabled || !guiding || !hasDest) {
                        pendingTargetKey = "";
                        activeRouteKey = "";
                        currentPolyline = Collections.emptyList();
                        currentPayload = null;
                        latestRoutePointsCount = 0;
                        latestRoutePolyline = Collections.emptyList();
                        offRouteSinceMs = 0L;
                        consecutiveFailures = 0;
                        nextAllowedRetryMs = 0L;
                        pendingPush = false;
                        latestRouteStatus = !txEnabled ? "tx off" : "idle";
                        if (!clearSentForIdle) {
                            byte[] clearPayload = encodeCarrotRoutePayload(null);
                            pushRoutePayloadToTargets(clearPayload);
                            clearSentForIdle = true;
                            lastPushMs = now;
                            appendTraceLine(traceFile, "ROUTE7709: cleared");
                        }
                        Thread.sleep(LOOP_MS);
                        continue;
                    }

                    StringBuilder kb = new StringBuilder(96);
                    for (int i = 0; i < activeWps.size(); i++) {
                        double[] wp = activeWps.get(i);
                        kb.append(String.format(Locale.US, "%.5f,%.5f;", wp[0], wp[1]));
                    }
                    kb.append(String.format(Locale.US, "%.5f,%.5f", destLon, destLat));
                    String targetKey = kb.toString();

                    if (!targetKey.equals(pendingTargetKey)) {
                        pendingTargetKey = targetKey;
                        targetChangedAtMs = now;
                        offRouteSinceMs = 0L;
                    }

                    boolean targetDebounced = (now - targetChangedAtMs) >= TARGET_DEBOUNCE_MS;
                    boolean needInitialQuery = targetDebounced && !targetKey.equals(activeRouteKey);

                    boolean needOffRouteRequery = false;
                    if (targetKey.equals(activeRouteKey) && !currentPolyline.isEmpty()) {
                        if (gpsValid) {
                            double distM = minDistanceToPolylineMeters(curLat, curLon, currentPolyline);
                            if (distM > OFF_ROUTE_DIST_M) {
                                if (offRouteSinceMs == 0L) {
                                    offRouteSinceMs = now;
                                }
                            } else {
                                offRouteSinceMs = 0L;
                            }
                        } else {
                            offRouteSinceMs = 0L;
                        }
                        boolean distOffRoute = offRouteSinceMs > 0L && (now - offRouteSinceMs) >= OFF_ROUTE_HOLD_MS;
                        if ((naviRerouting || distOffRoute)
                                && (now - lastOsrmQueryMs) >= REROUTE_COOLDOWN_MS) {
                            needOffRouteRequery = true;
                        }
                    }

                    if ((needInitialQuery || needOffRouteRequery) && now >= nextAllowedRetryMs) {
                        if (!gpsValid) {
                            latestRouteStatus = "waiting GPS";
                        } else {
                            latestRouteStatus = "querying OSRM";
                            List<double[]> fetched = null;
                            String lastErr = "";
                            for (String baseUrl : OSRM_BASE_URLS) {
                                try {
                                    String url = buildOsrmDrivingUrl(baseUrl, curLat, curLon, activeWps, destLat, destLon);
                                    byte[] raw = httpOrHttpsDownload(url, 2, 5000, 8000);
                                    String json = new String(raw, UTF8);
                                    List<double[]> pts = parseOsrmRoutePolyline(json);
                                    if (pts.size() >= 2) {
                                        fetched = pts;
                                        break;
                                    }
                                    lastErr = "empty polyline";
                                } catch (Exception e) {
                                    lastErr = e.getClass().getSimpleName() + ": " + e.getMessage();
                                }
                            }
                            lastOsrmQueryMs = now;
                            if (fetched != null && fetched.size() >= 2) {
                                List<double[]> limited = limitRoutePoints(fetched, NAVI_ROUTE_MAX_POINTS);
                                byte[] payload = encodeCarrotRoutePayload(limited);
                                activeRouteKey = targetKey;
                                currentPolyline = limited;
                                currentPayload = payload;
                                latestRoutePointsCount = limited.size();
                                latestRoutePolyline = limited;
                                latestRouteStatus = "osrm ok (" + limited.size() + "pt)";
                                consecutiveFailures = 0;
                                nextAllowedRetryMs = 0L;
                                offRouteSinceMs = 0L;
                                clearSentForIdle = false;
                                pendingPush = true;
                                appendTraceLine(traceFile, "OSRM_OK: points=" + limited.size() + " target=" + targetKey);
                            } else {
                                consecutiveFailures++;
                                long shift = Math.min(4, Math.max(0, consecutiveFailures - 1));
                                long backoffMs = Math.min(MAX_RETRY_BACKOFF_MS, MIN_RETRY_BACKOFF_MS << shift);
                                nextAllowedRetryMs = now + backoffMs;
                                latestRouteStatus = "osrm retry (" + consecutiveFailures + "): " + lastErr;
                                appendTraceLine(traceFile, "OSRM_FAIL: " + lastErr);
                            }
                        }
                    }

                    if (currentPayload != null && !currentPolyline.isEmpty()) {
                        String disc = discoveredCarrotIp;
                        boolean hasFreshDisc = disc != null && !disc.isEmpty() && (now - discoveredCarrotTimeMs) < 30000L;
                        boolean ipChanged = hasFreshDisc && !disc.equals(lastSyncedIp);
                        boolean keepAliveDue = (now - lastPushMs) >= KEEP_ALIVE_PUSH_MS;
                        boolean retryDue = pendingPush && (now - lastPushAttemptMs) >= PUSH_RETRY_INTERVAL_MS;
                        if (pendingPush && lastPushAttemptMs == 0L) {
                            retryDue = true;
                        }
                        if (ipChanged || keepAliveDue || retryDue) {
                            lastPushAttemptMs = now;
                            String pushedIp = pushRoutePayloadToTargets(currentPayload);
                            if (pushedIp != null) {
                                lastSyncedIp = pushedIp;
                                lastPushMs = now;
                                pendingPush = false;
                                clearSentForIdle = false;
                                latestRouteStatus = "synced " + latestRoutePointsCount + "pt -> " + pushedIp;
                            } else {
                                pendingPush = true;
                                latestRouteStatus = "osrm " + latestRoutePointsCount + "pt (7709 waiting)";
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(LOOP_MS);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean gotAny = false;
        while ((b = in.read()) != -1) {
            gotAny = true;
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
        }
        if (!gotAny && buf.size() == 0) return null;
        return new String(buf.toByteArray(), UTF8);
    }

    private static int parseHttpStatus(String statusLine) {
        String[] parts = statusLine.trim().split("\\s+");
        if (parts.length >= 2) {
            return parseIntSafe(parts[1], -1);
        }
        return -1;
    }

    private static byte[] readChunkedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readAsciiLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int chunkSize = Integer.parseInt(sizeLine.trim(), 16);
            if (chunkSize == 0) {
                readAsciiLine(in);
                break;
            }
            byte[] buf = new byte[chunkSize];
            int readTotal = 0;
            while (readTotal < chunkSize) {
                int r = in.read(buf, readTotal, chunkSize - readTotal);
                if (r < 0) throw new IOException("Unexpected EOF in chunked body");
                readTotal += r;
            }
            out.write(buf);
            readAsciiLine(in); // trailing CRLF
        }
        return out.toByteArray();
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    public static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    static boolean isHmgApiInstalled() {
        return new File(HMGAPI_DAEMON_BIN).isFile();
    }

    static boolean isHmgApiPanelModInstalled() {
        return new File(HMGAPI_PANEL_MOD_JSON).isFile();
    }

    static String readInstalledHmgApiPanelVersion() {
        File mf = new File(HMGAPI_PANEL_MOD_JSON);
        if (!mf.isFile()) return "";
        try {
            String raw = new String(readAllBytes(new FileInputStream(mf)), UTF8);
            return extractJsonString(raw, "version");
        } catch (Throwable ignored) {
            return "";
        }
    }

    static int compareSemver(String a, String b) {
        String sa = a == null ? "" : a.trim();
        String sb = b == null ? "" : b.trim();
        if (sa.startsWith("v") || sa.startsWith("V")) sa = sa.substring(1);
        if (sb.startsWith("v") || sb.startsWith("V")) sb = sb.substring(1);
        int dashA = sa.indexOf('-');
        if (dashA >= 0) sa = sa.substring(0, dashA);
        int dashB = sb.indexOf('-');
        if (dashB >= 0) sb = sb.substring(0, dashB);
        String[] pa = sa.isEmpty() ? new String[0] : sa.split("\\.");
        String[] pb = sb.isEmpty() ? new String[0] : sb.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseSemverComponent(pa[i]) : 0;
            int vb = i < pb.length ? parseSemverComponent(pb[i]) : 0;
            if (va != vb) return va < vb ? -1 : 1;
        }
        return 0;
    }

    private static int parseSemverComponent(String part) {
        if (part == null) return 0;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            } else {
                break;
            }
        }
        if (digits.length() == 0) return 0;
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static String parseSha256Text(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        String tok = trimmed.split("\\s+")[0].toLowerCase(Locale.US);
        if (tok.length() != 64) return "";
        for (int i = 0; i < 64; i++) {
            char c = tok.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return "";
        }
        return tok;
    }

    static boolean needsHmgApiPanelSync(
            boolean hmgApiInstalled, boolean modInstalled, boolean force, String remotePanelVer, String installedPanelVer) {
        if (!hmgApiInstalled) return false;
        if (!modInstalled) return true;
        if (force) return true;
        if (remotePanelVer == null || remotePanelVer.trim().isEmpty()) return false;
        if (installedPanelVer == null || installedPanelVer.trim().isEmpty()) return true;
        return compareSemver(remotePanelVer.trim(), installedPanelVer.trim()) > 0;
    }

    private static int syncHmgApiPanelIfNeeded(String verJson, boolean force) {
        if (!isHmgApiInstalled()) {
            return 0;
        }
        String releasePanelVer = extractJsonString(verJson, "release_panel_version");
        String releasePanelUrl = extractJsonString(verJson, "release_panel_zip_url");
        String releasePanelShaUrl = extractJsonString(verJson, "release_panel_zip_sha256_url");
        if (releasePanelUrl.isEmpty() || releasePanelShaUrl.isEmpty()) {
            return 0;
        }
        boolean modInstalled = isHmgApiPanelModInstalled();
        String installedPanelVer = modInstalled ? readInstalledHmgApiPanelVersion() : "";
        if (!needsHmgApiPanelSync(true, modInstalled, force, releasePanelVer, installedPanelVer)) {
            return 0;
        }
        try {
            byte[] shaBytes = httpsDownloadWithTls12(releasePanelShaUrl, 5);
            String expectedPanelSha = parseSha256Text(new String(shaBytes, UTF8));
            if (expectedPanelSha.isEmpty()) {
                throw new IOException("Invalid release panel SHA-256");
            }

            System.out.println("[AutoUpdate] HMG-API detected; syncing panel mod "
                    + (releasePanelVer.isEmpty() ? "" : "v" + releasePanelVer + " ")
                    + "(installed=" + (installedPanelVer.isEmpty() ? "none" : installedPanelVer) + ")");
            byte[] zipBytes = httpsDownloadWithTls12(releasePanelUrl, 5);
            String actualSha = sha256Hex(zipBytes);
            if (!actualSha.equals(expectedPanelSha)) {
                throw new IOException("Panel ZIP SHA-256 mismatch: expected=" + expectedPanelSha + " actual=" + actualSha);
            }

            ensureRamTmpDir();
            File tmpZip = new File(PANEL_TMP_ZIP_PATH);
            writeBytesNoSync(tmpZip, zipBytes);
            try {
                CommandResult pingRes = execCommandWithStatus(new String[]{HMGAPI_DAEMON_BIN, "ping"}, 10000L);
                if (pingRes.exitCode != 0) {
                    CommandResult daemonRes = execCommandWithStatus(new String[]{HMGAPI_DAEMON_BIN, "daemon"}, 15000L);
                    System.out.println("[AutoUpdate] hmgapid daemon start rc=" + daemonRes.exitCode
                            + (daemonRes.output.isEmpty() ? "" : " (" + daemonRes.output.trim() + ")"));
                    try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
                }

                boolean wasNewInstall = !isHmgApiPanelModInstalled();
                CommandResult instRes = execCommandWithStatus(
                        new String[]{HMGAPI_DAEMON_BIN, "engine", "install", tmpZip.getAbsolutePath()},
                        30000L
                );
                if (instRes.exitCode != 0) {
                    System.out.println("[AutoUpdate] HMG-API panel install failed rc=" + instRes.exitCode
                            + ": " + instRes.output.trim());
                    return -1;
                }

                CommandResult applyRes = execCommandWithStatus(
                        new String[]{HMGAPI_DAEMON_BIN, "engine", "apply"},
                        60000L
                );
                if (applyRes.exitCode != 0) {
                    System.out.println("[AutoUpdate] HMG-API panel apply failed rc=" + applyRes.exitCode
                            + ": " + applyRes.output.trim());
                    if (wasNewInstall) {
                        execCommandWithStatus(
                                new String[]{HMGAPI_DAEMON_BIN, "engine", "remove", HMGAPI_PANEL_MOD_ID},
                                15000L
                        );
                    }
                    return -1;
                }

                CommandResult appsRes = execCommandWithStatus(
                        new String[]{HMGAPI_DAEMON_BIN, "engine", "apps"},
                        60000L
                );
                if (appsRes.exitCode != 0) {
                    System.out.println("[AutoUpdate] HMG-API panel apps sync warning rc=" + appsRes.exitCode
                            + (appsRes.output.isEmpty() ? "" : ": " + appsRes.output.trim()));
                }

                StatusDashboardOverlay.invalidatePanelPackageCache();
                System.out.println("[AutoUpdate] HMG-API panel installed and applied (sha256="
                        + expectedPanelSha.substring(0, 12) + "...)");
                return 1;
            } finally {
                if (tmpZip.exists()) {
                    tmpZip.delete();
                }
            }
        } catch (Exception e) {
            System.out.println("[AutoUpdate] HMG-API panel sync skipped/failed: " + e.getMessage());
            return -1;
        }
    }

    public static int runAutoUpdate(String owner, String repo, String branch, String installDir, boolean force) {
        String nowStr = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        File statusNoteFile = new File(installDir, "config/last_update_status.txt");
        try {
            String baseUrl = "https://raw.githubusercontent.com/" + owner + "/" + repo + "/" + branch;
            String verUrl = baseUrl + "/version.json";
            System.out.println("[AutoUpdate] Checking " + verUrl);

            byte[] verBytes = httpsDownloadWithTls12(verUrl, 5);
            String verJson = new String(verBytes, UTF8);

            String remoteVersion = extractJsonString(verJson, "version");
            if (remoteVersion.isEmpty()) {
                System.out.println("[AutoUpdate] Invalid version.json");
                return 2;
            }

            File localVerFile = new File(installDir, "version.json");
            String localVersion = "";
            if (localVerFile.exists()) {
                byte[] localBytes = readAllBytes(new FileInputStream(localVerFile));
                localVersion = extractJsonString(new String(localBytes, UTF8), "version");
            }
            File jarFile = new File(installDir, "bin/carrotbridge.jar");
            boolean jarNeedsUpdate = !jarFile.exists() || !remoteVersion.equals(BRIDGE_VERSION);

            System.out.println("[AutoUpdate] Local version=" + localVersion + " (jar=" + BRIDGE_VERSION + "), Remote version=" + remoteVersion);
            if (!force && remoteVersion.equals(localVersion) && !jarNeedsUpdate) {
                int panelRes = syncHmgApiPanelIfNeeded(verJson, false);
                if (panelRes == 1) {
                    String panelMsg = "분할화면 패널 자동 설치·적용 완료 (v" + BRIDGE_VERSION + ", " + nowStr + ")";
                    lastAutoUpdateStatus = panelMsg;
                    try { writeBytesAtomic(statusNoteFile, (panelMsg + "\n").getBytes(UTF8)); } catch (Exception ignored) {}
                    writePendingUpdatePopup(buildPopupInfoFromVersionJson(
                            verJson, BRIDGE_VERSION, remoteVersion, false, true, ""));
                    healStaleServicePidFile(installDir);
                    return 11;
                }
                System.out.println("[AutoUpdate] Already up to date.");
                String msg = "최신 버전 유지 중 (v" + BRIDGE_VERSION + ", 내비ON 확인: " + nowStr + ")";
                lastAutoUpdateStatus = msg;
                try { writeBytesAtomic(statusNoteFile, (msg + "\n").getBytes(UTF8)); } catch (Exception ignored) {}
                return 0;
            }

            // 1. Update scripts/configs listed in version.json "files" block
            Pattern fileEntryPattern = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\\{\\s*\"remote\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"sha256\"\\s*:\\s*\"([0-9a-fA-F]{64})\"");
            Matcher m = fileEntryPattern.matcher(verJson);
            int updatedCount = 0;
            while (m.find()) {
                String relTarget = m.group(1);
                String remotePath = m.group(2);
                String expectedSha = m.group(3).toLowerCase(Locale.US);

                File targetFile = new File(installDir, relTarget);
                String currentSha = targetFile.exists() ? sha256Hex(readAllBytes(new FileInputStream(targetFile))) : "";
                if (!force && expectedSha.equals(currentSha)) {
                    continue;
                }

                String fileUrl = remotePath.startsWith("https://") ? remotePath : (baseUrl + "/" + remotePath);
                byte[] fileBytes = httpsDownloadWithTls12(fileUrl, 5);
                String actualSha = sha256Hex(fileBytes);
                if (!actualSha.equals(expectedSha)) {
                    throw new IOException("SHA-256 mismatch for " + relTarget + ": expected=" + expectedSha + " actual=" + actualSha);
                }

                backupAndWriteAtomic(targetFile, fileBytes);
                updatedCount++;
                System.out.println("[AutoUpdate] Updated " + relTarget + " (sha256=" + actualSha.substring(0, 12) + "...)");
            }

            // 2. Check release JAR (carrotbridge.jar + carrotbridge.jar.sha256)
            String releaseJarUrl = extractJsonString(verJson, "release_jar_url");
            String releaseShaUrl = extractJsonString(verJson, "release_jar_sha256_url");
            if (!releaseJarUrl.isEmpty() && !releaseShaUrl.isEmpty()) {
                try {
                    byte[] shaBytes = httpsDownloadWithTls12(releaseShaUrl, 5);
                    String expectedJarSha = new String(shaBytes, UTF8).trim().split("\\s+")[0].toLowerCase(Locale.US);
                    if (expectedJarSha.length() == 64) {
                        String currentJarSha = jarFile.exists() ? sha256Hex(readAllBytes(new FileInputStream(jarFile))) : "";
                        if (force || !expectedJarSha.equals(currentJarSha)) {
                            byte[] jarBytes = httpsDownloadWithTls12(releaseJarUrl, 5);
                            String actualJarSha = sha256Hex(jarBytes);
                            if (!actualJarSha.equals(expectedJarSha)) {
                                throw new IOException("JAR SHA-256 mismatch: expected=" + expectedJarSha + " actual=" + actualJarSha);
                            }
                            backupAndWriteAtomic(jarFile, jarBytes);
                            updatedCount++;
                            System.out.println("[AutoUpdate] Updated bin/carrotbridge.jar (sha256=" + actualJarSha.substring(0, 12) + "...)");
                        }
                    }
                } catch (Exception jarEx) {
                    System.out.println("[AutoUpdate] Release JAR check failed: " + jarEx.getMessage());
                    if (jarNeedsUpdate) {
                        // Do not mark local version.json as up-to-date if the required JAR update failed
                        return 1;
                    }
                }
            }

            // 3. Optional HMG-API split-screen panel mod install/update (no-op when HMG-API is absent)
            int panelRes = syncHmgApiPanelIfNeeded(verJson, force);

            writeBytesAtomic(localVerFile, verBytes);
            System.out.println("[AutoUpdate] Update completed successfully (" + updatedCount + " files updated to v" + remoteVersion + ").");
            String doneMsg;
            if (updatedCount > 0) {
                doneMsg = "새 버전(v" + remoteVersion + ") 업데이트 완료"
                        + (panelRes == 1 ? " · 분할화면 패널 적용" : "")
                        + " (" + nowStr + ")";
            } else if (panelRes == 1) {
                doneMsg = "분할화면 패널 자동 설치·적용 완료 (v" + remoteVersion + ", " + nowStr + ")";
            } else {
                doneMsg = "최신 버전 유지 중 (v" + remoteVersion + ", 내비ON 확인: " + nowStr + ")";
            }
            lastAutoUpdateStatus = doneMsg;
            try { writeBytesAtomic(statusNoteFile, (doneMsg + "\n").getBytes(UTF8)); } catch (Exception ignored) {}
            if (updatedCount > 0 || panelRes == 1) {
                String fallbackChangelogMd = "";
                if (extractJsonStringUnescaped(verJson, "release_notes").isEmpty()) {
                    try {
                        byte[] mdBytes = httpsDownloadWithTls12(baseUrl + "/changelog/v" + remoteVersion + ".md", 5);
                        fallbackChangelogMd = new String(mdBytes, UTF8);
                    } catch (Exception ignored) {
                    }
                }
                String prevVer = !localVersion.isEmpty() ? localVersion : BRIDGE_VERSION;
                writePendingUpdatePopup(buildPopupInfoFromVersionJson(
                        verJson, prevVer, remoteVersion, updatedCount > 0, panelRes == 1, fallbackChangelogMd));
            }
            healStaleServicePidFile(installDir);
            if (updatedCount > 0) return 10; // 10 signals caller to restart daemon
            if (panelRes == 1) return 11;    // 11 signals panel mod installed/applied live (no daemon restart)
            return 0;
        } catch (Exception e) {
            System.out.println("[AutoUpdate] Error: " + e.getMessage());
            String errMsg = "내비 켜질 때 1회 자동 확인 (최근 확인 실패: " + nowStr + ")";
            lastAutoUpdateStatus = errMsg;
            try { writeBytesAtomic(statusNoteFile, (errMsg + "\n").getBytes(UTF8)); } catch (Exception ignored) {}
            healStaleServicePidFile(installDir);
            return 1;
        }
    }

    private static void healStaleServicePidFile(String installDir) {
        try {
            File svcPidFile = new File(SVC_PID_FILE_PATH);
            File legacySvcPidFile = new File("/data/local/tmp/carrotbridge_svc.pid");
            File targetPidFile = svcPidFile.isFile() ? svcPidFile : (legacySvcPidFile.isFile() ? legacySvcPidFile : null);
            if (targetPidFile == null) return;
            String pidStr = new String(readAllBytes(new FileInputStream(targetPidFile)), UTF8).trim();
            if (pidStr.isEmpty()) return;
            File cmdlineFile = new File("/proc/" + pidStr + "/cmdline");
            boolean isReallyBridgeDaemon = false;
            if (cmdlineFile.isFile()) {
                String cmdline = new String(readAllBytes(new FileInputStream(cmdlineFile)), UTF8);
                if (cmdline.contains("bridge-daemon.sh")) {
                    isReallyBridgeDaemon = true;
                }
            }
            if (!isReallyBridgeDaemon) {
                System.out.println("[AutoUpdate] Removing stale carrotbridge_svc.pid (" + pidStr + ") and starting bridge-daemon.sh");
                targetPidFile.delete();
                legacySvcPidFile.delete();
                new File(JAVA_PID_FILE_PATH).delete();
                new File("/data/local/tmp/carrotbridge_java.pid").delete();
                File daemonScript = new File(installDir, "svc/bridge-daemon.sh");
                if (daemonScript.isFile()) {
                    new ProcessBuilder("/system/bin/sh", daemonScript.getAbsolutePath()).start();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static final class UpdatePopupInfo {
        final String title;
        final String versionBadge;
        final String subtitle;
        final String notes;

        UpdatePopupInfo(String title, String versionBadge, String subtitle, String notes) {
            this.title = title == null ? "" : title;
            this.versionBadge = versionBadge == null ? "" : versionBadge;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.notes = notes == null ? "" : notes;
        }
    }

    private static String stripMarkdownInline(String s) {
        if (s == null || s.isEmpty()) return "";
        String cleaned = s.replaceAll(":[a-zA-Z0-9_+-]+:", "");
        cleaned = cleaned.replace("**", "").replace("`", "");
        cleaned = cleaned.replaceAll("\\s{2,}", " ").trim();
        return cleaned;
    }

    static String formatMarkdownChangelogForPopup(String md) {
        if (md == null || md.isEmpty()) return "";
        String[] rawLines = md.split("\\r?\\n");
        StringBuilder out = new StringBuilder();
        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("# ") || "---".equals(trimmed)) {
                continue;
            }
            String formatted = null;
            if (trimmed.startsWith("## ")) {
                String heading = stripMarkdownInline(trimmed.substring(3));
                if (!heading.isEmpty()) {
                    formatted = "[" + heading + "]";
                }
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                int leading = 0;
                while (leading < rawLine.length() && rawLine.charAt(leading) == ' ') {
                    leading++;
                }
                String body = stripMarkdownInline(trimmed.substring(2));
                if (!body.isEmpty()) {
                    formatted = (leading >= 2) ? ("  - " + body) : ("• " + body);
                }
            } else {
                String cleaned = stripMarkdownInline(trimmed);
                if (!cleaned.isEmpty()) {
                    formatted = cleaned;
                }
            }
            if (formatted != null) {
                if (out.length() > 0) out.append('\n');
                out.append(formatted);
            }
        }
        return out.toString();
    }

    static String serializeUpdatePopup(UpdatePopupInfo info) {
        if (info == null) return "";
        String t = info.title.replace('\r', ' ').replace('\n', ' ');
        String v = info.versionBadge.replace('\r', ' ').replace('\n', ' ');
        String s = info.subtitle.replace('\r', ' ').replace('\n', ' ');
        return "TITLE=" + t + "\n"
                + "VERSION=" + v + "\n"
                + "SUBTITLE=" + s + "\n"
                + "---\n"
                + info.notes + "\n";
    }

    static UpdatePopupInfo parseUpdatePopup(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String[] lines = raw.split("\\r?\\n", -1);
        String title = "";
        String ver = "";
        String sub = "";
        StringBuilder notes = new StringBuilder();
        boolean inBody = false;
        for (String line : lines) {
            if (!inBody) {
                if ("---".equals(line)) {
                    inBody = true;
                } else if (line.startsWith("TITLE=")) {
                    title = line.substring(6).trim();
                } else if (line.startsWith("VERSION=")) {
                    ver = line.substring(8).trim();
                } else if (line.startsWith("SUBTITLE=")) {
                    sub = line.substring(9).trim();
                }
            } else {
                if (notes.length() > 0) notes.append('\n');
                notes.append(line);
            }
        }
        String noteStr = notes.toString().trim();
        if (title.isEmpty() && noteStr.isEmpty()) return null;
        if (title.isEmpty()) title = "자동 업데이트 완료";
        return new UpdatePopupInfo(title, ver, sub, noteStr);
    }

    static boolean isRecentOtaStatusForVersion(String statusText, long ageMs, String currentVersion) {
        if (statusText == null || currentVersion == null || currentVersion.isEmpty()) return false;
        if (ageMs < 0L || ageMs > 180000L) return false;
        return statusText.contains("새 버전(v" + currentVersion + ") 업데이트 완료");
    }

    static UpdatePopupInfo buildPopupInfoFromVersionJson(
            String verJson,
            String prevVersion,
            String remoteVersion,
            boolean bridgeUpdated,
            boolean panelUpdated,
            String fallbackChangelogMd) {
        String ver = (remoteVersion != null && !remoteVersion.isEmpty())
                ? remoteVersion
                : extractJsonString(verJson, "version");
        String panelVer = extractJsonString(verJson, "release_panel_version");

        String notes = "";
        if (!bridgeUpdated && panelUpdated) {
            notes = extractJsonStringUnescaped(verJson, "release_panel_notes").trim();
        }
        if (notes.isEmpty()) {
            notes = extractJsonStringUnescaped(verJson, "release_notes").trim();
        }
        if (notes.isEmpty() && fallbackChangelogMd != null && !fallbackChangelogMd.isEmpty()) {
            notes = formatMarkdownChangelogForPopup(fallbackChangelogMd);
        }
        if (notes.isEmpty()) {
            if (panelUpdated && !bridgeUpdated) {
                notes = "[HMG-API 분할화면 패널]\n"
                        + "• HMG-API 순정 앱 메뉴 · 사용자 버튼(★) · 분할화면 위젯이 최신 버전으로 자동 적용되었습니다.\n"
                        + "• 앱 메뉴나 ★ 버튼이 새로 추가된 경우 다음 부팅(재부팅) 후 바로 사용할 수 있습니다.";
            } else {
                notes = "[안내]\n"
                        + "• 최신 버전(v" + ver + ")으로 자동 업데이트되었습니다.\n"
                        + (panelUpdated ? "• HMG-API 분할화면 패널도 함께 최신 버전으로 적용되었습니다.\n" : "")
                        + "• 자세한 내용은 GitHub 저장소의 변경 이력에서 확인할 수 있습니다.";
            }
        }

        String title = bridgeUpdated ? "자동 업데이트 완료" : "분할화면 패널 업데이트";
        String badge;
        if (bridgeUpdated) {
            if (prevVersion != null && !prevVersion.isEmpty() && !prevVersion.equals(ver) && !ver.isEmpty()) {
                badge = "v" + prevVersion + " → v" + ver;
            } else {
                badge = ver.isEmpty() ? ("v" + BRIDGE_VERSION) : ("v" + ver);
            }
        } else {
            badge = !panelVer.isEmpty() ? ("패널 v" + panelVer) : ("v" + BRIDGE_VERSION);
        }

        String subtitle;
        if (bridgeUpdated && panelUpdated) {
            subtitle = "새 버전 및 HMG-API 분할화면 패널이 자동으로 적용되었습니다.";
        } else if (bridgeUpdated) {
            subtitle = "새 버전이 자동으로 적용되어 브릿지가 재시작되었습니다.";
        } else {
            subtitle = "HMG-API 분할화면 · 앱 메뉴 패키지가 자동으로 적용되었습니다.";
        }
        return new UpdatePopupInfo(title, badge, subtitle, notes);
    }

    private static void writePendingUpdatePopup(UpdatePopupInfo info) {
        if (info == null) return;
        try {
            ensureRamTmpDir();
            writeBytesNoSync(new File(UPDATE_POPUP_PAYLOAD_PATH), serializeUpdatePopup(info).getBytes(UTF8));
        } catch (Throwable ignored) {
        }
    }

    private static UpdatePopupInfo consumePendingUpdatePopup() {
        File f = new File(UPDATE_POPUP_PAYLOAD_PATH);
        if (!f.isFile()) return null;
        try {
            byte[] raw = readAllBytes(new FileInputStream(f));
            f.delete();
            return parseUpdatePopup(new String(raw, UTF8));
        } catch (Throwable ignored) {
            try { f.delete(); } catch (Throwable ignored2) {}
            return null;
        }
    }

    private static void markUpdatePopupShownInRam(String version) {
        if (version == null || version.isEmpty()) return;
        try {
            ensureRamTmpDir();
            writeBytesNoSync(new File(RAM_TMP_DIR + "/carrotbridge_popup_shown_" + version), "1\n".getBytes(UTF8));
        } catch (Throwable ignored) {
        }
    }

    private static UpdatePopupInfo detectRecentOtaUpgradeForPopup(String installDir, String currentVersion, long nowMs) {
        if (installDir == null || currentVersion == null || currentVersion.isEmpty()) return null;
        File shownMarker = new File(RAM_TMP_DIR + "/carrotbridge_popup_shown_" + currentVersion);
        if (shownMarker.isFile()) return null;
        File statusFile = new File(installDir, "config/last_update_status.txt");
        if (!statusFile.isFile()) return null;
        try {
            long ageMs = nowMs - statusFile.lastModified();
            String statusText = new String(readAllBytes(new FileInputStream(statusFile)), UTF8);
            if (!isRecentOtaStatusForVersion(statusText, ageMs, currentVersion)) {
                return null;
            }
            File localVerFile = new File(installDir, "version.json");
            String verJson = localVerFile.isFile()
                    ? new String(readAllBytes(new FileInputStream(localVerFile)), UTF8)
                    : "";
            boolean panelApplied = statusText.contains("분할화면 패널");
            return buildPopupInfoFromVersionJson(verJson, "", currentVersion, true, panelApplied, "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static UpdatePopupInfo loadInstalledPopupPreview(String installDir, String currentVersion) {
        String verJson = "";
        try {
            File localVerFile = new File(installDir, "version.json");
            if (localVerFile.isFile()) {
                verJson = new String(readAllBytes(new FileInputStream(localVerFile)), UTF8);
            }
        } catch (Throwable ignored) {
        }
        return buildPopupInfoFromVersionJson(verJson, "", currentVersion, true, false, "");
    }

    private static String extractJsonString(String json, String key) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"");
        Matcher m = p.matcher(json);
        return m.find() ? m.group(1).trim() : "";
    }

    private static void backupAndWriteAtomic(File target, byte[] content) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        if (target.exists()) {
            File bak = new File(target.getAbsolutePath() + ".bak");
            copyFile(target, bak);
        }
        writeBytesAtomic(target, content);
        if (target.getName().endsWith(".sh")) {
            target.setExecutable(true, false);
        }
    }

    private static void writeBytesAtomic(File target, byte[] content) throws IOException {
        writeBytesInternal(target, content, true);
    }

    static void writeBytesNoSync(File target, byte[] content) throws IOException {
        writeBytesInternal(target, content, false);
    }

    private static void writeBytesInternal(File target, byte[] content, boolean syncDisk) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(content);
            if (syncDisk) {
                fos.getFD().sync();
            }
        } finally {
            fos.close();
        }
        if (!syncDisk) {
            tmp.setReadable(true, false);
        }
        if (target.exists() && !tmp.renameTo(target)) {
            target.delete();
            tmp.renameTo(target);
        } else {
            tmp.renameTo(target);
        }
        if (!syncDisk) {
            target.setReadable(true, false);
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        try {
            byte[] data = readAllBytes(in);
            writeBytesAtomic(dst, data);
        } finally {
            in.close();
        }
    }

    // =========================================================================
    // MAP BUTTON 3-PRESS STATUS DASHBOARD OVERLAY UI (Android 4.4.2 System UI)
    // =========================================================================

    public static final class StatusDashboardOverlay {
        private static volatile String installDir = "/data/nemesis/apps/carrotnavi.bridge";
        private static volatile NavState navStateRef = null;
        private static volatile Object uiHandler = null;
        private static volatile Object windowManager = null;
        private static volatile Object sysContext = null;
        private static volatile Object rootOverlayView = null;
        // Created when the user opens WiFi(Client) settings: bridge-daemon.sh skips auto-hotspot maintenance while it
        // exists (AP and STA cannot run concurrently on this Broadcom firmware). Deleted by the daemon on every boot.
        private static final String HOTSPOT_PAUSE_FILE = HOTSPOT_PAUSE_FILE_PATH;
        static final long AUTO_CLOSE_DURATION_MS = 60000L;
        static final long UPDATE_POPUP_AUTO_CLOSE_MS = 20000L;
        private static volatile boolean isVisible = false;
        private static volatile long shownAtMs = 0L;
        private static volatile boolean autoClosePaused = false;
        private static volatile long autoCloseRemainingMs = AUTO_CLOSE_DURATION_MS;
        private static volatile Object updatePopupRootView = null;
        private static volatile Object updatePopupCountdownBtn = null;
        private static volatile Object updatePopupCountdownIcon = null;
        private static volatile Object updatePopupCountdownText = null;
        private static volatile boolean updatePopupVisible = false;
        private static volatile long updatePopupShownAtMs = 0L;
        private static volatile boolean updatePopupPaused = false;
        private static volatile long updatePopupRemainMs = UPDATE_POPUP_AUTO_CLOSE_MS;
        private static volatile int updatePopupPausedStyleState = -1;
        private static volatile String actionBannerMsg = "";
        private static volatile long lastSysBadgeMs = 0L;
        private static volatile String cachedSysBadgeText = "CPU --   RAM --";
        private static volatile String cachedCpuText = "--";
        private static volatile String cachedRamText = "--";
        private static volatile long lastCpuTotalTicks = 0L;
        private static volatile long lastCpuIdleTicks = 0L;
        private static volatile int lastCpuLoadPct = 0;
        private static volatile File cachedThermalFile = null;
        private static volatile boolean thermalSearchDone = false;

        private static long computeRemainingMsForDuration(long durationMs, long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            if (paused) {
                return Math.max(1000L, Math.min(durationMs, pausedRemainMs));
            }
            return durationMs - Math.max(0L, nowMs - shownMs);
        }

        private static String formatCountdownForDuration(long durationMs, long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            long remMs = computeRemainingMsForDuration(durationMs, shownMs, paused, pausedRemainMs, nowMs);
            long maxSec = durationMs / 1000L;
            long remSec = Math.min(maxSec, Math.max(1L, (remMs + 999L) / 1000L));
            return paused ? (remSec + "초 · 일시정지") : (remSec + "초 후 닫힘");
        }

        static long computeAutoCloseRemainingMs(long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            return computeRemainingMsForDuration(AUTO_CLOSE_DURATION_MS, shownMs, paused, pausedRemainMs, nowMs);
        }

        static boolean shouldAutoClose(long shownMs, boolean paused, long nowMs) {
            if (paused) return false;
            return (nowMs - shownMs) >= AUTO_CLOSE_DURATION_MS;
        }

        static String formatCountdownText(long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            return formatCountdownForDuration(AUTO_CLOSE_DURATION_MS, shownMs, paused, pausedRemainMs, nowMs);
        }

        static long computeUpdatePopupRemainingMs(long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            return computeRemainingMsForDuration(UPDATE_POPUP_AUTO_CLOSE_MS, shownMs, paused, pausedRemainMs, nowMs);
        }

        static boolean shouldAutoCloseUpdatePopup(long shownMs, boolean paused, long nowMs) {
            if (paused) return false;
            return (nowMs - shownMs) >= UPDATE_POPUP_AUTO_CLOSE_MS;
        }

        static String formatUpdatePopupCountdownText(long shownMs, boolean paused, long pausedRemainMs, long nowMs) {
            return formatCountdownForDuration(UPDATE_POPUP_AUTO_CLOSE_MS, shownMs, paused, pausedRemainMs, nowMs);
        }

        private static void resetAutoCloseState(long nowMs) {
            shownAtMs = nowMs;
            autoClosePaused = false;
            autoCloseRemainingMs = AUTO_CLOSE_DURATION_MS;
            if (actionBannerMsg != null && actionBannerMsg.contains("자동 닫힘 카운터")) {
                actionBannerMsg = "";
            }
        }

        private static void toggleAutoClosePauseFromUi() {
            long now = System.currentTimeMillis();
            if (!autoClosePaused) {
                autoCloseRemainingMs = Math.max(1000L, Math.min(AUTO_CLOSE_DURATION_MS,
                        AUTO_CLOSE_DURATION_MS - Math.max(0L, now - shownAtMs)));
                autoClosePaused = true;
                long sec = Math.min(60L, Math.max(1L, (autoCloseRemainingMs + 999L) / 1000L));
                actionBannerMsg = "자동 닫힘 카운터 일시정지 (" + sec + "초 남음 · 다시 누르면 재개)";
            } else {
                long rem = Math.max(1000L, Math.min(AUTO_CLOSE_DURATION_MS, autoCloseRemainingMs));
                shownAtMs = now - (AUTO_CLOSE_DURATION_MS - rem);
                autoClosePaused = false;
                long sec = Math.min(60L, Math.max(1L, (rem + 999L) / 1000L));
                actionBannerMsg = "자동 닫힘 카운터 재개 (" + sec + "초 후 닫힘)";
            }
            refreshOnUiThread();
        }

        private static final Runnable REFRESH_TASK = new Runnable() {
            @Override
            public void run() {
                refreshOnUiThread();
            }
        };

        public static void init(final String dir, final NavState navState) {
            installDir = dir;
            navStateRef = navState;
            Thread uiThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Class<?> looperCls = Class.forName("android.os.Looper");
                        try {
                            looperCls.getMethod("prepareMainLooper").invoke(null);
                        } catch (Throwable ignored) {
                            looperCls.getMethod("prepare").invoke(null);
                        }
                        Object myLooper = looperCls.getMethod("myLooper").invoke(null);
                        Class<?> handlerCls = Class.forName("android.os.Handler");
                        uiHandler = handlerCls.getConstructor(looperCls).newInstance(myLooper);

                        System.out.println("[CarrotBridge] StatusDashboardOverlay UI Looper initialized.");
                        Method loopMethod = looperCls.getMethod("loop");
                        // Immortal Looper recovery loop: if any framework callback inside Looper.loop() throws an
                        // uncaught exception, log the cause and immediately resume pumping the MessageQueue so the
                        // UI thread never terminates and the overlay never freezes on screen.
                        while (true) {
                            try {
                                loopMethod.invoke(null);
                                break;
                            } catch (Throwable loopErr) {
                                Throwable cause = (loopErr.getCause() != null) ? loopErr.getCause() : loopErr;
                                System.out.println("[CarrotBridge] UI Looper caught exception (resuming loop): " + cause);
                            }
                        }
                    } catch (Throwable t) {
                        Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                        System.out.println("[CarrotBridge] StatusDashboardOverlay init skipped: " + cause);
                    }
                }
            }, "CarrotStatusUiThread");
            uiThread.setDaemon(true);
            uiThread.start();
        }

        private static boolean ensureUiContextOnUiThread() {
            if (sysContext != null && windowManager != null) {
                return true;
            }
            try {
                // Verify Android system_server services (window, display, activity) are ready before touching ActivityThread.
                // Calling ActivityThread.systemMain() before "display" service is registered leaves ActivityThread.mSystemContext
                // half-initialized with mPackageInfo=null.
                Class<?> smCls = Class.forName("android.os.ServiceManager");
                Method getSvc = smCls.getMethod("getService", String.class);
                if (getSvc.invoke(null, "window") == null
                        || getSvc.invoke(null, "display") == null
                        || getSvc.invoke(null, "activity") == null) {
                    System.out.println("[CarrotBridge] ensureUiContextOnUiThread deferred: system services not ready yet");
                    return false;
                }

                Class<?> atCls = Class.forName("android.app.ActivityThread");
                Object at = null;
                try {
                    at = atCls.getMethod("currentActivityThread").invoke(null);
                } catch (Throwable ignored) {
                }
                if (at == null) {
                    at = atCls.getMethod("systemMain").invoke(null);
                }
                if (at != null && sysContext == null) {
                    sysContext = atCls.getMethod("getSystemContext").invoke(at);
                }
                if (sysContext != null && windowManager == null) {
                    Method getSysSvc = sysContext.getClass().getMethod("getSystemService", String.class);
                    windowManager = getSysSvc.invoke(sysContext, "window");
                }
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                System.out.println("[CarrotBridge] ensureUiContextOnUiThread failed: " + cause);
                sysContext = null;
                windowManager = null;
                try {
                    Class<?> atCls = Class.forName("android.app.ActivityThread");
                    java.lang.reflect.Field fSysCtx = atCls.getDeclaredField("mSystemContext");
                    fSysCtx.setAccessible(true);
                    fSysCtx.set(null, null);
                    java.lang.reflect.Field fCurAt = atCls.getDeclaredField("sCurrentActivityThread");
                    fCurAt.setAccessible(true);
                    fCurAt.set(null, null);
                } catch (Throwable ignored) {
                }
            }
            return sysContext != null && windowManager != null;
        }

        static Object getSysContext() {
            return sysContext;
        }

        public static void toggle() {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    if (isVisible) {
                        hideOnUiThread();
                    } else {
                        showOnUiThread();
                    }
                }
            });
        }

        public static void show() {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    showOnUiThread();
                }
            });
        }

        public static void hide() {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    hideOnUiThread();
                }
            });
        }

        private static void postToUi(Runnable r) {
            Object h = uiHandler;
            if (h == null) return;
            try {
                h.getClass().getMethod("post", Runnable.class).invoke(h, r);
            } catch (Throwable ignored) {
            }
        }

        private static void postDelayedToUi(Runnable r, long delayMs) {
            Object h = uiHandler;
            if (h == null) return;
            try {
                h.getClass().getMethod("postDelayed", Runnable.class, long.class).invoke(h, r, delayMs);
            } catch (Throwable ignored) {
            }
        }

        private static void removeCallbacksFromUi(Runnable r) {
            Object h = uiHandler;
            if (h == null) return;
            try {
                h.getClass().getMethod("removeCallbacks", Runnable.class).invoke(h, r);
            } catch (Throwable ignored) {
            }
        }

        private static final String PANEL_PKG = "com.hkg.carrotbridge.panel";
        private static final String PANEL_RECEIVER = "com.hkg.carrotbridge.panel.CarrotPanelWidget";
        private static final String ACTION_PANEL_UPDATE = "com.hkg.carrotbridge.panel.ACTION_UPDATE";
        private static final int FLAG_INCLUDE_STOPPED_PACKAGES = 0x00000020;
        private static volatile long lastPanelPkgCheckMs = 0L;
        private static volatile boolean panelPkgInstalled = false;

        public static void invalidatePanelPackageCache() {
            lastPanelPkgCheckMs = 0L;
        }

        public static void notifyPanelWidget(final PanelSnapshot snap) {
            if (snap == null) return;
            postToUi(new Runnable() {
                @Override
                public void run() {
                    sendPanelUpdateOnUiThread(snap);
                }
            });
        }

        private static void sendPanelUpdateOnUiThread(PanelSnapshot snap) {
            if (!ensureUiContextOnUiThread() || sysContext == null) return;
            long now = System.currentTimeMillis();
            if (lastPanelPkgCheckMs == 0L || (now - lastPanelPkgCheckMs) > 30000L) {
                lastPanelPkgCheckMs = now;
                try {
                    Object pm = sysContext.getClass().getMethod("getPackageManager").invoke(sysContext);
                    panelPkgInstalled = pm != null
                            && pm.getClass().getMethod("getPackageInfo", String.class, int.class)
                                    .invoke(pm, PANEL_PKG, 0) != null;
                } catch (Throwable ignored) {
                    panelPkgInstalled = false;
                }
            }
            if (!panelPkgInstalled) return;
            try {
                Class<?> intentCls = Class.forName("android.content.Intent");
                Class<?> compCls = Class.forName("android.content.ComponentName");
                Object intent = intentCls.getConstructor(String.class).newInstance(ACTION_PANEL_UPDATE);
                Object comp = compCls.getConstructor(String.class, String.class).newInstance(PANEL_PKG, PANEL_RECEIVER);
                intentCls.getMethod("setComponent", compCls).invoke(intent, comp);
                intentCls.getMethod("addFlags", int.class).invoke(intent, FLAG_INCLUDE_STOPPED_PACKAGES);
                Method putStr = intentCls.getMethod("putExtra", String.class, String.class);
                Method putInt = intentCls.getMethod("putExtra", String.class, int.class);
                Method putLong = intentCls.getMethod("putExtra", String.class, long.class);
                putStr.invoke(intent, "bridgeVersion", BRIDGE_VERSION);
                putInt.invoke(intent, "commaTone", snap.commaTone);
                putStr.invoke(intent, "commaValue", snap.commaValue);
                putStr.invoke(intent, "commaSub", snap.commaSub);
                putInt.invoke(intent, "gpsTone", snap.gpsTone);
                putStr.invoke(intent, "gpsValue", snap.gpsValue);
                putStr.invoke(intent, "gpsSub", snap.gpsSub);
                putInt.invoke(intent, "gpsMeterPct", snap.gpsMeterPct);
                putInt.invoke(intent, "radioTone", snap.radioTone);
                putStr.invoke(intent, "radioIcon", snap.radioIcon);
                putStr.invoke(intent, "radioValue", snap.radioValue);
                putStr.invoke(intent, "radioSub", snap.radioSub);
                putLong.invoke(intent, "timestampMs", snap.timestampMs);
                sysContext.getClass().getMethod("sendBroadcast", intentCls).invoke(sysContext, intent);
            } catch (Throwable ignored) {
            }
        }

        // =====================================================================================
        // FULL-SCREEN DASHBOARD  (Gen5W 10.25" panel: 1920x720 px @ 240 dpi = 1280x480 dp)
        // Concept E: Warm Charcoal Bento Tiles + Genesis Copper-Gold Accent + Road-Sign Symbols
        // =====================================================================================

        private static final int C_BG = 0xFF141517;
        private static final int C_CARD = 0xFF1C1E22;
        private static final int C_INSET = 0xFF232529;
        private static final int C_CHIP = 0xFF202226;
        private static final int C_BTN = 0xFF26292F;
        private static final int C_BORDER = 0xFF2A2D33;
        private static final int C_BORDER_STRONG = 0xFF35383E;
        private static final int C_DIVIDER = 0xFF2A2D33;
        private static final int C_TRACK = 0xFF2A2D33;
        private static final int C_TEXT = 0xFFF2EFE9;
        private static final int C_TEXT_2 = 0xFFC9C4BA;
        private static final int C_MUTED = 0xFF9B968D;
        private static final int C_FAINT = 0xFF75716A;
        private static final int C_ACCENT = 0xFFE29E4F;
        private static final int C_ON_ACCENT = 0xFF141517;
        private static final int C_INFO = 0xFF62B5F6;
        private static final int C_INFO_TEXT = 0xFF8CC8FA;
        private static final int C_OK = 0xFF7AD1A5;
        private static final int C_WARN = 0xFFF59E0B;
        private static final int C_PAUSE_BG = 0xFF2D2414;
        private static final int C_SIGN_RED = 0xFFC93A3A;
        private static final int C_SIGN_BLUE = 0xFF2B7DE9;
        private static final int C_OFF = 0xFF35383E;
        private static final int C_WHITE = 0xFFF6F4EF;
        private static final int C_VIOLET = 0xFFC4B5FD;
        private static final int C_BUMP_BG = 0xFF242019;
        private static final int C_BUMP_BORDER = 0xFF4A3A24;
        private static final int C_BUMP_BTN = 0xFF332C21;
        private static final int C_BUMP_ACTIVE_BG = 0xFF2B2314;
        private static final int C_BUMP_YELLOW = 0xFFFACC15;
        private static final int C_BUMP_YELLOW_DARK = 0xFFEAB308;
        private static final int[] BUMP_PRESETS_M = new int[]{40, 60, 80, 100, 120};

        private static final Map<String, Object> EVENT_SIGN_CACHE = new HashMap<String, Object>();

        private static final float MATCH = -1f;
        private static final float WRAP = -2f;
        private static final int G_CENTER = 17;
        private static final int G_CV = 16;
        private static final int G_LEFT_CV = 0x13;
        private static final int G_RIGHT_CV = 0x15;

        /** Views of the dashboard that change on refresh (null while hidden). Concept E Bento UI. */
        private static final class Dash {
            Object root;
            // Top bar
            Object versionPill, tabStatus, tabSettings, topDots, topDotComma, topDotGps, topDotRadio;
            Object countdownBtn, countdownIcon, countdownText;
            Object messageText;
            Object statusBody, settingsBody;
            // 타일 홈 tab: Hero speed & event spotlight
            Object heroTile, roadSign, roadLabel, speedText, eventPill;
            Object evZoneIdle, evZoneActive, evSignImg, evTitle, evBadge, evMainNum, evMainUnit, evExcess;
            Object evBarFill, evBarRest, evSecSectionStats, evSecRemain, evSecRemainUnit, evSecAvgLabel, evSecAvg, evSecLimit;
            Object evBarWrap, evDistRow, evSecStrip, evSecIcon, evSecText, evSecDist;
            Object heroRouteText, heroCodeText;
            // 타일 홈 tab: Direct-action Bento controls
            Object txTile, txVal, txSub, secTile, secVal, secSub;
            Object bumpTile, bumpTileBadge, bumpDistVal;
            Object[] bumpPresetBtns = new Object[BUMP_PRESETS_M.length];
            // 타일 홈 tab: Right summary tiles (auto-hidden on narrow split windows)
            Object rightCol, gpsTileValue, gpsTileSub, gpsMeterFill, gpsMeterRest;
            Object radioTileLabel, radioTileValue, radioTileSub;
            // 무선 · 도구 tab
            Object segAp, segWifi, segOff, modeDesc, updateHint;
            Object diagIp, diagComma, diagTargets, diagRoute, diagGpsStatus, diagGpsPos, diagRadio, diagBridge, diagCpu, diagRam, diagBump;
            String tab = "status";
            int countdownStyleState = -1;
            int heroSignState = -1;
            String heroEventKey = "";
            String secStripKey = "";
            String gpsToneKey = "";
            int bumpHighlightState = -1;
            int bumpPresetSelected = -1;
            boolean splitCompactApplied = false;
            boolean splitCompactInit = false;
            String gpsDiagKey = "";
        }

        private static volatile Dash dash = null;

        /** Small reflection layout kit (the bridge is compiled without android.jar). */
        private static final class U {
            final Object ctx;
            final float density;
            final Class<?> tvCls;
            final Constructor<?> llCtor, tvCtor, viewCtor, llLp3;
            final Method addView, setPadding, setOrientation, llSetGravity, tvSetGravity;

            U(Object ctx) throws Exception {
                this.ctx = ctx;
                Class<?> ctxCls = Class.forName("android.content.Context");
                Class<?> viewCls = Class.forName("android.view.View");
                Class<?> vgCls = Class.forName("android.view.ViewGroup");
                Class<?> vgLpCls = Class.forName("android.view.ViewGroup$LayoutParams");
                Class<?> llCls = Class.forName("android.widget.LinearLayout");
                Class<?> llLpCls = Class.forName("android.widget.LinearLayout$LayoutParams");
                tvCls = Class.forName("android.widget.TextView");
                llCtor = llCls.getConstructor(ctxCls);
                tvCtor = tvCls.getConstructor(ctxCls);
                viewCtor = viewCls.getConstructor(ctxCls);
                llLp3 = llLpCls.getConstructor(int.class, int.class, float.class);
                addView = vgCls.getMethod("addView", viewCls, vgLpCls);
                setPadding = viewCls.getMethod("setPadding", int.class, int.class, int.class, int.class);
                setOrientation = llCls.getMethod("setOrientation", int.class);
                llSetGravity = llCls.getMethod("setGravity", int.class);
                tvSetGravity = tvCls.getMethod("setGravity", int.class);
                float den = 1.5f;
                try {
                    Object res = ctx.getClass().getMethod("getResources").invoke(ctx);
                    Object dm = res.getClass().getMethod("getDisplayMetrics").invoke(res);
                    den = dm.getClass().getField("density").getFloat(dm);
                } catch (Throwable ignored) {
                }
                density = den > 0.5f ? den : 1.5f;
            }

            int dp(float v) {
                return Math.round(v * density);
            }

            int size(float v) {
                return v < 0f ? (int) v : dp(v);
            }

            Object ll(int orientation, int gravity) throws Exception {
                Object l = llCtor.newInstance(ctx);
                setOrientation.invoke(l, orientation);
                llSetGravity.invoke(l, gravity);
                return l;
            }

            Object text(String s, float sp, int color, boolean bold) throws Exception {
                Object t = tvCtor.newInstance(ctx);
                setTextViewStyle(t, s, sp, color, bold);
                tvCls.getMethod("setIncludeFontPadding", boolean.class).invoke(t, false);
                return t;
            }

            Object singleLine(Object tv) throws Exception {
                tvCls.getMethod("setSingleLine", boolean.class).invoke(tv, true);
                Class<?> truncCls = Class.forName("android.text.TextUtils$TruncateAt");
                tvCls.getMethod("setEllipsize", truncCls).invoke(tv, truncCls.getField("END").get(null));
                return tv;
            }

            Object gravity(Object tv, int g) throws Exception {
                tvSetGravity.invoke(tv, g);
                return tv;
            }

            Object view() throws Exception {
                return viewCtor.newInstance(ctx);
            }

            /** w/h: dp, or MATCH / WRAP. Margins in dp. */
            Object add(Object parent, Object child, float w, float h, float weight,
                       float ml, float mt, float mr, float mb) throws Exception {
                Object lp = llLp3.newInstance(size(w), size(h), weight);
                setMargins(lp, dp(ml), dp(mt), dp(mr), dp(mb));
                addView.invoke(parent, child, lp);
                return child;
            }

            Object add(Object parent, Object child, float w, float h) throws Exception {
                return add(parent, child, w, h, 0f, 0f, 0f, 0f, 0f);
            }

            Object pad(Object v, float l, float t, float r, float b) throws Exception {
                setPadding.invoke(v, dp(l), dp(t), dp(r), dp(b));
                return v;
            }

            Object bg(Object v, int fill, int stroke, float strokeDp, float radiusDp) throws Exception {
                setRoundedBg(v, fill, stroke, strokeDp > 0f ? Math.max(1, dp(strokeDp)) : 0, dp(radiusDp));
                return v;
            }

            Object icon(String key, int color, float strokeW) throws Exception {
                Object v = view();
                setIconDrawable(v, key, color, strokeW);
                return v;
            }

            Object card() throws Exception {
                Object c = ll(1, 0);
                bg(c, C_CARD, C_BORDER, 1f, 16f);
                pad(c, 18f, 16f, 18f, 16f);
                return c;
            }

            Object inset(int orientation) throws Exception {
                Object c = ll(orientation, orientation == 0 ? G_CV : 0);
                bg(c, C_INSET, C_INSET, 0f, 12f);
                return c;
            }

            /** Vertical-flex filler (CSS margin-top: auto). */
            void vSpacer(Object parent) throws Exception {
                add(parent, view(), MATCH, 0f, 1f, 0f, 0f, 0f, 0f);
            }
        }

        // ---- Line icons: 24x24 stroke paths drawn with ShapeDrawable(PathShape) (no VectorDrawable on API 19) ----

        private static String iconSpec(String key) {
            if ("right".equals(key)) return "M7 21 L7 12 Q7 8 11 8 L19 8 M15 4 L19 8 L15 12";
            if ("left".equals(key)) return "M17 21 L17 12 Q17 8 13 8 L5 8 M9 4 L5 8 L9 12";
            if ("slight_right".equals(key)) return "M8 21 L8 14 Q8 11 10 9 L16 3 M10 3 L16 3 L16 9";
            if ("slight_left".equals(key)) return "M16 21 L16 14 Q16 11 14 9 L8 3 M14 3 L8 3 L8 9";
            if ("uturn".equals(key)) return "M16 21 L16 9 Q16 4 11.5 4 Q7 4 7 9 L7 14 M3 11 L7 15 L11 11";
            if ("roundabout".equals(key)) return "O 12 10 5 M12 22 L12 15 M17 10 L21 10 M19 8 L21 10 L19 12";
            if ("flag".equals(key)) return "M5 21 L5 4 L16 4 L14 8 L16 12 L5 12";
            if ("toll".equals(key)) return "M4 20 L20 20 M6 20 L6 9 M18 20 L18 9 M4 9 L20 9 M9 13 L15 13";
            if ("nav".equals(key)) return "M12 2 L19 21 L12 17 L5 21 Z";
            if ("wifi".equals(key)) return "M2.5 9 Q12 0.5 21.5 9 M5.5 12.5 Q12 6.8 18.5 12.5 M8.5 16 Q12 13 15.5 16 O 12 19.5 1";
            if ("wifi_small".equals(key)) return "M5 12.5 Q12 6 19 12.5 M8.5 16 Q12 13 15.5 16 O 12 19.5 1";
            if ("hotspot".equals(key)) return "O 12 12 2 M7.8 7.8 Q5.3 12 7.8 16.2 M16.2 7.8 Q18.7 12 16.2 16.2 M5 5 Q0.8 12 5 19 M19 5 Q23.2 12 19 19";
            if ("sliders".equals(key)) return "M4 7 L14 7 M18 7 L20 7 M4 17 L8 17 M12 17 L20 17 O 16 7 2 O 10 17 2";
            if ("refresh".equals(key)) return "M20 12 Q20 20 12 20 Q4 20 4 12 Q4 4 12 4 Q15.5 4 17.7 6.3 M20 4 L20 9 L15 9";
            if ("download".equals(key)) return "M12 4 L12 15 M7 10 L12 15 L17 10 M5 20 L19 20";
            if ("close".equals(key)) return "M6 6 L18 18 M18 6 L6 18";
            if ("pause".equals(key)) return "M8 5 L8 19 M16 5 L16 19";
            if ("play".equals(key)) return "M8 5 L19 12 L8 19 Z";
            if ("camera".equals(key)) return "M8 3 L16 3 Q17 3 17 4 L17 13 Q17 14 16 14 L8 14 Q7 14 7 13 L7 4 Q7 3 8 3 Z O12 8.5 2 M12 14 L12 20 M9 21 L15 21 M4 6 L2.5 5 M4 10 L2 10 M20 6 L21.5 5 M20 10 L22 10";
            if ("section".equals(key)) return "O3 12 1.5 O21 12 1.5 M8 12 L8.2 12 M12 12 L16.5 12 M14 9 L17 12 L14 15";
            if ("bump".equals(key)) return "M12 2 L22 20 L2 20 Z M6.5 16 L8.5 16 Q12 9 15.5 16 L17.5 16";
            if ("comma".equals(key)) return "M4 12 L20 4 L14 20 L11 13 Z";
            if ("satellite".equals(key)) return "M5 9 L9 5 L13 9 L9 13 Z M11 15 L15 11 L19 15 L15 19 Z M11 9 L13 11 M4 20 Q7.5 19 8 16";
            if ("chevron".equals(key)) return "M9 6 L15 12 L9 18";
            return "M12 21 L12 4 M6 10 L12 4 L18 10"; // straight
        }

        static final String[] ICON_KEYS = {"right", "left", "slight_right", "slight_left", "uturn", "roundabout", "flag",
                "toll", "nav", "wifi", "wifi_small", "hotspot", "sliders", "refresh", "download", "close", "pause", "play",
                "camera", "section", "bump", "comma", "satellite", "chevron", "straight"};

        /**
         * Parses an icon spec into {Character cmd, float[] args} entries (absolute coords on a 24x24 grid).
         * M x y | L x y | Q cx cy x y | O cx cy r (circle) | Z. A command letter may be glued to its
         * first number ("M7") or stand alone ("O 12 10 5"). Throws on a wrong argument count.
         */
        static List<Object[]> parseIconSpec(String spec) {
            List<Object[]> out = new ArrayList<Object[]>();
            String[] t = spec.trim().split("\\s+");
            int i = 0;
            while (i < t.length) {
                String tok = t[i];
                char c = tok.charAt(0);
                List<Float> nums = new ArrayList<Float>();
                if (tok.length() > 1) nums.add(Float.valueOf(tok.substring(1)));
                i++;
                while (i < t.length && !Character.isLetter(t[i].charAt(0))) {
                    nums.add(Float.valueOf(t[i]));
                    i++;
                }
                int need = c == 'M' || c == 'L' ? 2 : c == 'Q' ? 4 : c == 'O' ? 3 : c == 'Z' ? 0 : -1;
                if (need < 0 || nums.size() != need) {
                    throw new IllegalArgumentException("Bad icon command '" + c + "' with " + nums.size() + " args in: " + spec);
                }
                float[] n = new float[need];
                for (int k = 0; k < need; k++) n[k] = nums.get(k).floatValue();
                out.add(new Object[]{Character.valueOf(c), n});
            }
            return out;
        }

        private static void setIconDrawable(Object view, String key, int color, float strokeW) throws Exception {
            Class<?> pathCls = Class.forName("android.graphics.Path");
            Object path = pathCls.getConstructor().newInstance();
            Method moveTo = pathCls.getMethod("moveTo", float.class, float.class);
            Method lineTo = pathCls.getMethod("lineTo", float.class, float.class);
            Method quadTo = pathCls.getMethod("quadTo", float.class, float.class, float.class, float.class);
            Method close = pathCls.getMethod("close");
            Class<?> dirCls = Class.forName("android.graphics.Path$Direction");
            Object cw = dirCls.getField("CW").get(null);
            Method addCircle = pathCls.getMethod("addCircle", float.class, float.class, float.class, dirCls);

            for (Object[] cmd : parseIconSpec(iconSpec(key))) {
                char c = ((Character) cmd[0]).charValue();
                float[] n = (float[]) cmd[1];
                if (c == 'M') moveTo.invoke(path, n[0], n[1]);
                else if (c == 'L') lineTo.invoke(path, n[0], n[1]);
                else if (c == 'Q') quadTo.invoke(path, n[0], n[1], n[2], n[3]);
                else if (c == 'O') addCircle.invoke(path, n[0], n[1], n[2], cw);
                else if (c == 'Z') close.invoke(path);
            }

            Class<?> pathShapeCls = Class.forName("android.graphics.drawable.shapes.PathShape");
            Object shape = pathShapeCls.getConstructor(pathCls, float.class, float.class).newInstance(path, 24f, 24f);
            Class<?> shapeCls = Class.forName("android.graphics.drawable.shapes.Shape");
            Class<?> sdCls = Class.forName("android.graphics.drawable.ShapeDrawable");
            Object sd = sdCls.getConstructor(shapeCls).newInstance(shape);
            Object paint = sdCls.getMethod("getPaint").invoke(sd);
            Class<?> paintCls = Class.forName("android.graphics.Paint");
            paintCls.getMethod("setAntiAlias", boolean.class).invoke(paint, true);
            paintCls.getMethod("setColor", int.class).invoke(paint, color);
            Class<?> styleCls = Class.forName("android.graphics.Paint$Style");
            paintCls.getMethod("setStyle", styleCls).invoke(paint, styleCls.getField("STROKE").get(null));
            paintCls.getMethod("setStrokeWidth", float.class).invoke(paint, strokeW);
            Class<?> capCls = Class.forName("android.graphics.Paint$Cap");
            paintCls.getMethod("setStrokeCap", capCls).invoke(paint, capCls.getField("ROUND").get(null));
            Class<?> joinCls = Class.forName("android.graphics.Paint$Join");
            paintCls.getMethod("setStrokeJoin", joinCls).invoke(paint, joinCls.getField("ROUND").get(null));
            Class<?> drawableCls = Class.forName("android.graphics.drawable.Drawable");
            Class.forName("android.view.View").getMethod("setBackgroundDrawable", drawableCls).invoke(view, sd);
        }

        static String turnIconKey(int t) {
            switch (t) {
                case 12: case 16: return "left";
                case 13: case 19: return "right";
                case 14: return "uturn";
                case 6: case 43: case 73: case 74: case 101: case 104: case 111: case 114: case 117: case 123: case 124:
                    return "slight_right";
                case 7: case 17: case 44: case 75: case 76: case 102: case 105: case 112: case 115: case 118:
                    return "slight_left";
                case 153: case 154: case 249: return "toll";
                case 201: return "flag";
                default:
                    if (t >= 131 && t <= 142) return "roundabout";
                    return "straight";
            }
        }

        static String fmtDistNum(int m) {
            if (m >= 1000) return String.format(Locale.US, "%.1f", m / 1000.0);
            return String.valueOf(Math.max(0, m));
        }

        static String fmtDistUnit(int m) {
            return m >= 1000 ? "km" : "m";
        }

        static String fmtDist(int m) {
            return fmtDistNum(m) + " " + fmtDistUnit(m);
        }

        /** Drops leading emoji / symbols from legacy banner messages ("✅ 완료" -> "완료"). */
        static String stripLeadingSymbols(String s) {
            if (s == null) return "";
            int i = 0;
            while (i < s.length() && !Character.isLetterOrDigit(s.charAt(i))) i++;
            return s.substring(i).trim();
        }

        /** HKMC raw DisplayType names such as "0xd" or "Unknown display type(0x72)" are not useful as a crossroad label. */
        static String cleanGuideText(String s) {
            if (s == null) return "";
            String t = s.trim();
            if (t.matches("(?i)0x[0-9a-f]+") || t.toUpperCase(Locale.US).startsWith("UNKNOWN DISPLAY TYPE")) {
                return "";
            }
            return t;
        }

        private static String readWlanIpv4() {
            return readWlanNetInfo().localIp;
        }

        static boolean isSoftApMode(String wlanIp) {
            if ("softap".equals(getSystemProperty("tcc.wifi.firmware.mode", ""))
                    && "ok".equals(getSystemProperty("wlan.driver.status", ""))) {
                return true;
            }
            return "192.168.0.1".equals(wlanIp);
        }

        static boolean isSoftApMode(WlanNetInfo wlan) {
            if (wlan == null || "wlan0".equals(wlan.ifaceName)) {
                return isSoftApMode(wlan != null ? wlan.localIp : "");
            }
            if (isUsbWlanIfaceName(wlan.ifaceName)) {
                try {
                    File pidFile = new File("/data/local/tmp/usbwifi_hotspot/hostapd.pid");
                    if (pidFile.isFile()) {
                        String pid = readFirstLineQuick(pidFile);
                        if (pid != null) {
                            pid = pid.trim();
                            if (!pid.isEmpty() && new File("/proc/" + pid).isDirectory()) {
                                return true;
                            }
                        }
                    }
                    File apState = new File("/data/local/tmp/usbwifi_hotspot/ap_rules.state");
                    if (apState.isFile()) {
                        String first = readFirstLineQuick(apState);
                        if (first != null && ("RULE_IFACE=" + wlan.ifaceName).equals(first.trim())) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                }
                return "192.168.43.1".equals(wlan.localIp) || "192.168.0.1".equals(wlan.localIp);
            }
            return isSoftApMode(wlan.localIp);
        }

        /** "ap" | "wifi" | "off" from config/hotspot_auto.conf + config/wifi_auto.conf. */
        private static String currentBootWirelessMode() {
            return currentBootWirelessMode(installDir);
        }

        static String currentBootWirelessMode(String dir) {
            if (isBootAutoHotspotEnabled(dir)) return "ap";
            if (isBootAutoWifiEnabled(dir)) return "wifi";
            return "off";
        }

        private static void setVisible(Object v, boolean on) throws Exception {
            Class.forName("android.view.View").getMethod("setVisibility", int.class).invoke(v, on ? 0 : 8);
        }

        private static void setTextIfChanged(Object tv, String s) throws Exception {
            Class<?> tvCls = Class.forName("android.widget.TextView");
            Object cur = tvCls.getMethod("getText").invoke(tv);
            if (cur == null || !cur.toString().equals(s)) {
                tvCls.getMethod("setText", CharSequence.class).invoke(tv, s);
            }
        }

        private static void setTextColor(Object tv, int color) throws Exception {
            Class.forName("android.widget.TextView").getMethod("setTextColor", int.class).invoke(tv, color);
        }

        private static void setBold(Object tv, boolean bold) throws Exception {
            Class<?> tfCls = Class.forName("android.graphics.Typeface");
            Object tf = tfCls.getField(bold ? "DEFAULT_BOLD" : "DEFAULT").get(null);
            Class.forName("android.widget.TextView").getMethod("setTypeface", tfCls, int.class).invoke(tv, tf, bold ? 1 : 0);
        }

        private static void setLayoutGravity(Object linearLayout, int g) throws Exception {
            Class.forName("android.widget.LinearLayout").getMethod("setGravity", int.class).invoke(linearLayout, g);
        }

        private static void setWeight(Object view, float w) throws Exception {
            Class<?> viewCls = Class.forName("android.view.View");
            Object lp = viewCls.getMethod("getLayoutParams").invoke(view);
            if (lp == null) return;
            java.lang.reflect.Field f = lp.getClass().getField("weight");
            if (f.getFloat(lp) != w) {
                f.setFloat(lp, w);
                viewCls.getMethod("setLayoutParams", Class.forName("android.view.ViewGroup$LayoutParams")).invoke(view, lp);
            }
        }

        /** Two-child weighted bar: fill weight = pct, rest weight = 100 - pct. */
        private static void setBar(Object fill, Object rest, int pct) throws Exception {
            int p = Math.max(0, Math.min(100, pct));
            setWeight(fill, p);
            setWeight(rest, 100 - p);
            setVisible(fill, p > 0);
        }

        // Status tones {foreground, background, border}: 정상 (green) / 추측항법·무선 (blue) / 확인 필요 (amber) / 꺼짐 (grey)
        static final int TONE_OK = 0;
        static final int TONE_INFO = 1;
        static final int TONE_WARN = 2;
        static final int TONE_OFF = 3;
        private static final int[][] TONES = {
                {C_OK, 0xFF0F2A22, 0xFF1F5A45},
                {C_INFO, 0xFF0E2233, 0xFF1D4A66},
                {C_WARN, 0xFF2A2112, 0xFF6B4F16},
                {C_FAINT, C_BTN, C_OFF}
        };

        private static Object[] makeBar(U u, Object parent, float heightDp, int fillColor, float marginTop) throws Exception {
            Object track = u.ll(0, 0);
            u.bg(track, C_TRACK, C_TRACK, 0f, heightDp / 2f);
            Object fill = u.view();
            u.bg(fill, fillColor, fillColor, 0f, heightDp / 2f);
            Object rest = u.view();
            u.add(track, fill, 0f, MATCH, 0f, 0f, 0f, 0f, 0f);
            u.add(track, rest, 0f, MATCH, 100f, 0f, 0f, 0f, 0f);
            u.add(parent, track, MATCH, heightDp, 0f, 0f, marginTop, 0f, 0f);
            return new Object[]{fill, rest};
        }

        private static Object makeSegment(U u, Object parent, String label, float heightDp, float textSp,
                                          boolean first, Runnable action) throws Exception {
            Object seg = u.gravity(u.text(label, textSp, C_TEXT_2, false), G_CENTER);
            attachClickListener(seg, action);
            u.add(parent, seg, 0f, heightDp, 1f, first ? 0f : 4f, 0f, 0f, 0f);
            return seg;
        }

        private static void styleSegment(U u, Object seg, boolean active) throws Exception {
            if (active) {
                u.bg(seg, C_ACCENT, C_ACCENT, 0f, 8f);
                setTextColor(seg, C_ON_ACCENT);
            } else {
                u.bg(seg, C_INSET, C_INSET, 0f, 8f);
                setTextColor(seg, C_MUTED);
            }
            setBold(seg, true);
        }

        // ---- Event classification & Korean road-sign Canvas/Bitmap renderer (API 19 safe) ----

        static String resolveEventKind(CarrotPacket pkt) {
            if (pkt == null) return "idle";
            if (pkt.nSdiBlockType > 0 || pkt.uiSectionReleased || pkt.nSdiType == 3 || pkt.nSdiType == 4) {
                return "section";
            }
            int t = pkt.nSdiType >= 0 ? pkt.nSdiType : pkt.nSdiPlusType;
            if (t == 1 || t == 75) return "fixed";
            if (t == 7 || t == 8) return "mobile";
            if (t == 0 || t == 2 || t == 76) return "signal";
            if (t == 22) return "bump";
            if (t == 20) return "school";
            if (t >= 0) return "fixed";
            return "idle";
        }

        static boolean isEventActive(CarrotPacket pkt) {
            return !"idle".equals(resolveEventKind(pkt));
        }

        static String describeEventPill(CarrotPacket pkt, String kind) {
            if ("section".equals(kind)) {
                return (pkt != null && pkt.uiSectionReleased) ? "구간단속 · 탄력 해제" : "구간단속 중";
            }
            if ("fixed".equals(kind)) {
                return (pkt != null && pkt.nSdiType == 75) ? "고정식 후면 단속" : "고정식 단속";
            }
            if ("mobile".equals(kind)) return "이동식 단속";
            if ("signal".equals(kind)) {
                return (pkt != null && pkt.nSdiType == 76) ? "후면 신호·과속" : "신호 · 과속 단속";
            }
            if ("bump".equals(kind)) return "과속방지턱 주의";
            if ("school".equals(kind)) return "어린이보호구역";
            return "감시 중";
        }

        private static Object createSignImageView(Object ctx) throws Exception {
            Class<?> ivCls = Class.forName("android.widget.ImageView");
            Object iv = ivCls.getConstructor(Class.forName("android.content.Context")).newInstance(ctx);
            Class<?> stCls = Class.forName("android.widget.ImageView$ScaleType");
            ivCls.getMethod("setScaleType", stCls).invoke(iv, stCls.getField("FIT_CENTER").get(null));
            return iv;
        }

        private static void setSignBitmap(Object iv, String kind, int sizePx) {
            if (iv == null) return;
            try {
                String k = kind + "@" + sizePx;
                Object bmp = EVENT_SIGN_CACHE.get(k);
                if (bmp == null) {
                    bmp = renderEventSignBitmap(kind, sizePx);
                    if (bmp != null) EVENT_SIGN_CACHE.put(k, bmp);
                }
                if (bmp != null) {
                    iv.getClass().getMethod("setImageBitmap", Class.forName("android.graphics.Bitmap")).invoke(iv, bmp);
                }
            } catch (Throwable ignored) {
            }
        }

        /** Renders crisp multi-color Korean road-sign & camera bitmaps via reflection (100% API 19 compatible). */
        private static Object renderEventSignBitmap(String kind, int sz) throws Exception {
            Class<?> bmpCls = Class.forName("android.graphics.Bitmap");
            Class<?> cfgCls = Class.forName("android.graphics.Bitmap$Config");
            Object bmp = bmpCls.getMethod("createBitmap", int.class, int.class, cfgCls)
                    .invoke(null, Integer.valueOf(sz), Integer.valueOf(sz), cfgCls.getField("ARGB_8888").get(null));

            Class<?> canvasCls = Class.forName("android.graphics.Canvas");
            Object canvas = canvasCls.getConstructor(bmpCls).newInstance(bmp);
            Class<?> paintCls = Class.forName("android.graphics.Paint");
            Class<?> styleCls = Class.forName("android.graphics.Paint$Style");
            Class<?> capCls = Class.forName("android.graphics.Paint$Cap");
            Class<?> joinCls = Class.forName("android.graphics.Paint$Join");
            Class<?> alignCls = Class.forName("android.graphics.Paint$Align");
            Class<?> pathCls = Class.forName("android.graphics.Path");
            Class<?> rectFCls = Class.forName("android.graphics.RectF");
            Class<?> effCls = Class.forName("android.graphics.PathEffect");
            Class<?> dashCls = Class.forName("android.graphics.DashPathEffect");
            Class<?> tfCls = Class.forName("android.graphics.Typeface");

            Object fill = styleCls.getField("FILL").get(null);
            Object stroke = styleCls.getField("STROKE").get(null);
            Object capRound = capCls.getField("ROUND").get(null);
            Object joinRound = joinCls.getField("ROUND").get(null);

            Object p = paintCls.getConstructor(int.class).newInstance(Integer.valueOf(1)); // ANTI_ALIAS_FLAG
            Method mSetStyle = paintCls.getMethod("setStyle", styleCls);
            Method mSetColor = paintCls.getMethod("setColor", int.class);
            Method mSetSw = paintCls.getMethod("setStrokeWidth", float.class);
            Method mSetCap = paintCls.getMethod("setStrokeCap", capCls);
            Method mSetJoin = paintCls.getMethod("setStrokeJoin", joinCls);
            Method mSetEff = paintCls.getMethod("setPathEffect", effCls);
            Method mSetTextSize = paintCls.getMethod("setTextSize", float.class);
            Method mSetAlign = paintCls.getMethod("setTextAlign", alignCls);
            Method mSetTf = paintCls.getMethod("setTypeface", tfCls);

            Method dRR = canvasCls.getMethod("drawRoundRect", rectFCls, float.class, float.class, paintCls);
            Method dRect = canvasCls.getMethod("drawRect", float.class, float.class, float.class, float.class, paintCls);
            Method dCirc = canvasCls.getMethod("drawCircle", float.class, float.class, float.class, paintCls);
            Method dLine = canvasCls.getMethod("drawLine", float.class, float.class, float.class, float.class, paintCls);
            Method dPath = canvasCls.getMethod("drawPath", pathCls, paintCls);
            Method dText = canvasCls.getMethod("drawText", String.class, float.class, float.class, paintCls);
            Constructor<?> rfCtor = rectFCls.getConstructor(float.class, float.class, float.class, float.class);
            Method pMove = pathCls.getMethod("moveTo", float.class, float.class);
            Method pLine = pathCls.getMethod("lineTo", float.class, float.class);
            Method pQuad = pathCls.getMethod("quadTo", float.class, float.class, float.class, float.class);
            Method pCubic = pathCls.getMethod("cubicTo", float.class, float.class, float.class, float.class, float.class, float.class);
            Method pClose = pathCls.getMethod("close");

            float s = sz / 100f;
            mSetCap.invoke(p, capRound);
            mSetJoin.invoke(p, joinRound);

            if ("bump".equals(kind) || "school".equals(kind)) {
                Object tri = pathCls.getConstructor().newInstance();
                pMove.invoke(tri, 50f * s, 9f * s);
                pLine.invoke(tri, 92f * s, 86f * s);
                pLine.invoke(tri, 8f * s, 86f * s);
                pClose.invoke(tri);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFFF7C927); dPath.invoke(canvas, tri, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFFD12C2C); mSetSw.invoke(p, 8f * s); dPath.invoke(canvas, tri, p);
                mSetStyle.invoke(p, fill);
                if ("bump".equals(kind)) {
                    mSetColor.invoke(p, 0xFF181818);
                    dRR.invoke(canvas, rfCtor.newInstance(20f * s, 70f * s, 80f * s, 77.5f * s), 3.5f * s, 3.5f * s, p);
                    Object arch = pathCls.getConstructor().newInstance();
                    pMove.invoke(arch, 27f * s, 72f * s);
                    pCubic.invoke(arch, 31f * s, 48f * s, 69f * s, 48f * s, 73f * s, 72f * s);
                    pClose.invoke(arch);
                    dPath.invoke(canvas, arch, p);
                    mSetColor.invoke(p, 0xFFF7C927);
                    float[][] stripes = {{40, 45, 39, 34, 57}, {52, 57, 51, 46, 55}, {63, 67, 63, 59, 59}};
                    for (float[] st : stripes) {
                        Object sp = pathCls.getConstructor().newInstance();
                        pMove.invoke(sp, st[0] * s, st[4] * s);
                        pLine.invoke(sp, st[1] * s, st[4] * s);
                        pLine.invoke(sp, st[2] * s, 70f * s);
                        pLine.invoke(sp, st[3] * s, 70f * s);
                        pClose.invoke(sp);
                        dPath.invoke(canvas, sp, p);
                    }
                } else {
                    mSetColor.invoke(p, 0xFF181818);
                    mSetTf.invoke(p, tfCls.getField("DEFAULT_BOLD").get(null));
                    mSetAlign.invoke(p, alignCls.getField("CENTER").get(null));
                    mSetTextSize.invoke(p, 32f * s);
                    dText.invoke(canvas, "30", 50f * s, 74f * s, p);
                }
            } else if ("fixed".equals(kind)) {
                Object box = rfCtor.newInstance(8f * s, 8f * s, 92f * s, 92f * s);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF1E1A16); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFFEF4444); mSetSw.invoke(p, 5f * s); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFF64748B); dRR.invoke(canvas, rfCtor.newInstance(46f * s, 64f * s, 54f * s, 79f * s), 2f * s, 2f * s, p);
                mSetColor.invoke(p, 0xFF475569); dRR.invoke(canvas, rfCtor.newInstance(33f * s, 76f * s, 67f * s, 81.5f * s), 2.75f * s, 2.75f * s, p);
                Object top = pathCls.getConstructor().newInstance();
                pMove.invoke(top, 36f * s, 31f * s); pLine.invoke(top, 39f * s, 22f * s);
                pLine.invoke(top, 61f * s, 22f * s); pLine.invoke(top, 64f * s, 31f * s); pClose.invoke(top);
                mSetColor.invoke(p, 0xFFE2E8F0); dPath.invoke(canvas, top, p);
                mSetColor.invoke(p, 0xFFEF4444); dRR.invoke(canvas, rfCtor.newInstance(43f * s, 25f * s, 57f * s, 29f * s), 1.5f * s, 1.5f * s, p);
                mSetColor.invoke(p, 0xFFF8FAFC); dRR.invoke(canvas, rfCtor.newInstance(23f * s, 31f * s, 77f * s, 66f * s), 8f * s, 8f * s, p);
                mSetColor.invoke(p, 0xFFCBD5E1); dRR.invoke(canvas, rfCtor.newInstance(23f * s, 49f * s, 77f * s, 66f * s), 6f * s, 6f * s, p);
                mSetColor.invoke(p, 0xFFEF4444); dCirc.invoke(canvas, 67.5f * s, 39f * s, 3f * s, p);
                mSetColor.invoke(p, 0xFF0F172A); dCirc.invoke(canvas, 50f * s, 48.5f * s, 12.5f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFF334155); mSetSw.invoke(p, 2.5f * s); dCirc.invoke(canvas, 50f * s, 48.5f * s, 12.5f * s, p);
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFF3B82F6); dCirc.invoke(canvas, 50f * s, 48.5f * s, 7.5f * s, p);
                mSetColor.invoke(p, 0xFF0F172A); dCirc.invoke(canvas, 50f * s, 48.5f * s, 3.4f * s, p);
                mSetColor.invoke(p, 0xEBFFFFFF); dCirc.invoke(canvas, 47f * s, 45.5f * s, 2.3f * s, p);
            } else if ("mobile".equals(kind)) {
                Object box = rfCtor.newInstance(8f * s, 8f * s, 92f * s, 92f * s);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF201A13); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                Object dashEff = dashCls.getConstructor(float[].class, float.class).newInstance(new float[]{12f * s, 6f * s}, 0f);
                mSetEff.invoke(p, dashEff);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFFF97316); mSetSw.invoke(p, 5f * s); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                mSetEff.invoke(p, new Object[]{null});
                mSetColor.invoke(p, 0xFF94A3B8); mSetSw.invoke(p, 5.5f * s);
                dLine.invoke(canvas, 47f * s, 54f * s, 27f * s, 82f * s, p);
                dLine.invoke(canvas, 53f * s, 54f * s, 73f * s, 82f * s, p);
                mSetColor.invoke(p, 0xFF64748B); dLine.invoke(canvas, 50f * s, 54f * s, 50f * s, 83f * s, p);
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFF475569); dRR.invoke(canvas, rfCtor.newInstance(42f * s, 49f * s, 58f * s, 57f * s), 2f * s, 2f * s, p);
                Object camBox = rfCtor.newInstance(26f * s, 24f * s, 74f * s, 52f * s);
                mSetColor.invoke(p, 0xFFFFF7ED); dRR.invoke(canvas, camBox, 7f * s, 7f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFFF97316); mSetSw.invoke(p, 2.5f * s); dRR.invoke(canvas, camBox, 7f * s, 7f * s, p);
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFFFB923C); dRR.invoke(canvas, rfCtor.newInstance(59f * s, 30f * s, 68f * s, 35f * s), 1.5f * s, 1.5f * s, p);
                mSetColor.invoke(p, 0xFF0F172A); dCirc.invoke(canvas, 46f * s, 38f * s, 9.5f * s, p);
                mSetColor.invoke(p, 0xFFF97316); dCirc.invoke(canvas, 46f * s, 38f * s, 5f * s, p);
                mSetColor.invoke(p, 0xEBFFFFFF); dCirc.invoke(canvas, 43.5f * s, 35.5f * s, 2f * s, p);
            } else if ("signal".equals(kind)) {
                Object box = rfCtor.newInstance(8f * s, 8f * s, 92f * s, 92f * s);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF1F1818); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFFF59E0B); mSetSw.invoke(p, 5f * s); dRR.invoke(canvas, box, 20f * s, 20f * s, p);
                Object sigBox = rfCtor.newInstance(17f * s, 19f * s, 41f * s, 81f * s);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF111827); dRR.invoke(canvas, sigBox, 7f * s, 7f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFF64748B); mSetSw.invoke(p, 2.5f * s); dRR.invoke(canvas, sigBox, 7f * s, 7f * s, p);
                mSetStyle.invoke(p, fill);
                int[] bulbCol = {0xFFEF4444, 0xFFFACC15, 0xFF22C55E};
                int[] glintCol = {0xFFFCA5A5, 0xFFFEF08A, 0xFF86EFAC};
                float[] by = {32f, 50f, 68f};
                for (int i = 0; i < 3; i++) {
                    mSetColor.invoke(p, bulbCol[i]); dCirc.invoke(canvas, 29f * s, by[i] * s, 6.6f * s, p);
                    mSetColor.invoke(p, glintCol[i]); dCirc.invoke(canvas, 27f * s, (by[i] - 2f) * s, 1.9f * s, p);
                }
                mSetColor.invoke(p, 0xFF64748B); dRect.invoke(canvas, 41f * s, 47f * s, 49f * s, 53f * s, p);
                Object top = pathCls.getConstructor().newInstance();
                pMove.invoke(top, 55f * s, 34f * s); pLine.invoke(top, 58f * s, 26f * s);
                pLine.invoke(top, 73f * s, 26f * s); pLine.invoke(top, 76f * s, 34f * s); pClose.invoke(top);
                mSetColor.invoke(p, 0xFFE2E8F0); dPath.invoke(canvas, top, p);
                mSetColor.invoke(p, 0xFFEF4444); dRR.invoke(canvas, rfCtor.newInstance(60f * s, 28.5f * s, 71f * s, 32f * s), 1.2f * s, 1.2f * s, p);
                mSetColor.invoke(p, 0xFFF8FAFC); dRR.invoke(canvas, rfCtor.newInstance(48f * s, 34f * s, 83f * s, 66f * s), 7f * s, 7f * s, p);
                mSetColor.invoke(p, 0xFFCBD5E1); dRR.invoke(canvas, rfCtor.newInstance(48f * s, 50f * s, 83f * s, 66f * s), 5.5f * s, 5.5f * s, p);
                mSetColor.invoke(p, 0xFF0F172A); dCirc.invoke(canvas, 65.5f * s, 49.5f * s, 9.5f * s, p);
                mSetColor.invoke(p, 0xFF3B82F6); dCirc.invoke(canvas, 65.5f * s, 49.5f * s, 5.3f * s, p);
                mSetColor.invoke(p, 0xEBFFFFFF); dCirc.invoke(canvas, 63.3f * s, 47.3f * s, 1.7f * s, p);
            } else if ("section".equals(kind)) {
                Object box = rfCtor.newInstance(6f * s, 12f * s, 94f * s, 88f * s);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF10241E); dRR.invoke(canvas, box, 18f * s, 18f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFF34D399); mSetSw.invoke(p, 4.5f * s); dRR.invoke(canvas, box, 18f * s, 18f * s, p);
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFF1E3A32); dRR.invoke(canvas, rfCtor.newInstance(14f * s, 64f * s, 86f * s, 72f * s), 4f * s, 4f * s, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xCC34D399); mSetSw.invoke(p, 2.2f * s);
                Object laneDash = dashCls.getConstructor(float[].class, float.class).newInstance(new float[]{6f * s, 6f * s}, 0f);
                mSetEff.invoke(p, laneDash); dLine.invoke(canvas, 22f * s, 68f * s, 78f * s, 68f * s, p);
                mSetEff.invoke(p, new Object[]{null});
                mSetStyle.invoke(p, fill);
                mSetColor.invoke(p, 0xFF94A3B8);
                dRR.invoke(canvas, rfCtor.newInstance(22f * s, 34f * s, 27f * s, 66f * s), 2f * s, 2f * s, p);
                dRR.invoke(canvas, rfCtor.newInstance(73f * s, 34f * s, 78f * s, 66f * s), 2f * s, 2f * s, p);
                mSetColor.invoke(p, 0xFFF1F5F9);
                dRR.invoke(canvas, rfCtor.newInstance(16f * s, 25f * s, 38f * s, 39f * s), 3.5f * s, 3.5f * s, p);
                dRR.invoke(canvas, rfCtor.newInstance(62f * s, 25f * s, 84f * s, 39f * s), 3.5f * s, 3.5f * s, p);
                mSetColor.invoke(p, 0xFF0F172A);
                dCirc.invoke(canvas, 29f * s, 32f * s, 4f * s, p); dCirc.invoke(canvas, 71f * s, 32f * s, 4f * s, p);
                mSetColor.invoke(p, 0xFF34D399);
                dCirc.invoke(canvas, 29f * s, 32f * s, 2f * s, p); dCirc.invoke(canvas, 71f * s, 32f * s, 2f * s, p);
                mSetStyle.invoke(p, stroke); mSetSw.invoke(p, 3.5f * s);
                dLine.invoke(canvas, 39f * s, 49f * s, 61f * s, 49f * s, p);
                Object al = pathCls.getConstructor().newInstance();
                pMove.invoke(al, 43f * s, 44f * s); pLine.invoke(al, 37f * s, 49f * s); pLine.invoke(al, 43f * s, 54f * s);
                dPath.invoke(canvas, al, p);
                Object ar = pathCls.getConstructor().newInstance();
                pMove.invoke(ar, 57f * s, 44f * s); pLine.invoke(ar, 63f * s, 49f * s); pLine.invoke(ar, 57f * s, 54f * s);
                dPath.invoke(canvas, ar, p);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFFA7F3D0);
                mSetTf.invoke(p, tfCls.getField("DEFAULT_BOLD").get(null));
                mSetAlign.invoke(p, alignCls.getField("CENTER").get(null));
                mSetTextSize.invoke(p, 12.5f * s);
                dText.invoke(canvas, "AVG", 50f * s, 33f * s, p);
            } else {
                // "idle" calm blue shield check
                Object sh = pathCls.getConstructor().newInstance();
                pMove.invoke(sh, 50f * s, 10f * s);
                pLine.invoke(sh, 84f * s, 23f * s);
                pLine.invoke(sh, 84f * s, 50f * s);
                pCubic.invoke(sh, 84f * s, 71f * s, 69f * s, 85f * s, 50f * s, 92f * s);
                pCubic.invoke(sh, 31f * s, 85f * s, 16f * s, 71f * s, 16f * s, 50f * s);
                pLine.invoke(sh, 16f * s, 23f * s);
                pClose.invoke(sh);
                mSetStyle.invoke(p, fill); mSetColor.invoke(p, 0xFF162338); dPath.invoke(canvas, sh, p);
                mSetStyle.invoke(p, stroke); mSetColor.invoke(p, 0xFF3B82F6); mSetSw.invoke(p, 5f * s); dPath.invoke(canvas, sh, p);
                Object ck = pathCls.getConstructor().newInstance();
                pMove.invoke(ck, 35f * s, 51f * s); pLine.invoke(ck, 46f * s, 62f * s); pLine.invoke(ck, 67f * s, 39f * s);
                mSetColor.invoke(p, 0xFF60A5FA); mSetSw.invoke(p, 7.5f * s); dPath.invoke(canvas, ck, p);
            }
            return bmp;
        }

        /** Top-bar status chip: tone-colored icon + short value (콤마 IP / GPS 위성 수 / 핫스팟·WiFi). */
        private static Object[] makeStatusChip(U u, Object parent, String iconKey) throws Exception {
            Object chip = u.ll(0, G_CV);
            u.pad(chip, 9f, 0f, 11f, 0f);
            Object icon = u.icon(iconKey, C_FAINT, 2f);
            u.add(chip, icon, 20f, 20f);
            Object text = u.text("", 13f, C_FAINT, true);
            u.add(chip, text, WRAP, WRAP, 0f, 6f, 0f, 0f, 0f);
            u.add(parent, chip, WRAP, 36f, 0f, 0f, 0f, 6f, 0f);
            return new Object[]{chip, icon, text};
        }

        /** Restyles a status chip only when its icon or tone changed; returns the new cache key. */
        private static String applyChipTone(U u, Object chip, Object icon, Object text, String iconKey, int tone,
                                            String prevKey) throws Exception {
            String key = iconKey + "#" + tone;
            if (!key.equals(prevKey)) {
                int[] t = TONES[tone];
                u.bg(chip, t[1], t[2], 1f, 10f);
                setIconDrawable(icon, iconKey, t[0], 2f);
                setTextColor(text, t[0]);
            }
            return key;
        }

        /** 상태 tab connection tile: icon box + label / value / sub line (+ optional satellite meter). */
        private static Object[] makeConnTile(U u, Object parent, String label, String iconKey, boolean withMeter,
                                             float marginTop) throws Exception {
            Object tile = u.inset(0);
            u.pad(tile, 14f, 12f, 14f, 12f);
            Object box = u.ll(0, G_CENTER);
            u.bg(box, C_BTN, C_BTN, 0f, 12f);
            Object icon = u.icon(iconKey, C_FAINT, 2f);
            u.add(box, icon, 22f, 22f);
            u.add(tile, box, 42f, 42f);
            Object col = u.ll(1, 0);
            u.add(col, u.text(label, 12f, C_MUTED, false), WRAP, WRAP);
            Object value = u.singleLine(u.text("-", 19f, C_TEXT, true));
            u.add(col, value, MATCH, WRAP, 0f, 0f, 3f, 0f, 0f);
            Object sub = u.singleLine(u.text("", 13f, C_MUTED, false));
            u.add(col, sub, MATCH, WRAP, 0f, 0f, 3f, 0f, 0f);
            Object[] meter = withMeter ? makeBar(u, col, 6f, C_OK, 6f) : new Object[]{null, null};
            u.add(tile, col, 0f, WRAP, 1f, 12f, 0f, 0f, 0f);
            u.add(parent, tile, MATCH, WRAP, 0f, 0f, marginTop, 0f, 0f);
            return new Object[]{icon, value, sub, meter[0], meter[1]};
        }

        /** 설정 tab diagnostics row (label left, value right) with a hairline divider below. */
        private static Object makeDiagRow(U u, Object parent, String label) throws Exception {
            Object row = u.ll(0, G_CV);
            u.pad(row, 0f, 4.5f, 0f, 4.5f);
            u.add(row, u.text(label, 13.5f, C_MUTED, false), WRAP, WRAP);
            Object value = u.singleLine(u.gravity(u.text("-", 13.5f, C_TEXT, false), G_RIGHT_CV));
            u.add(row, value, 0f, WRAP, 1f, 12f, 0f, 0f, 0f);
            u.add(parent, row, MATCH, WRAP);
            Object line = u.view();
            Class.forName("android.view.View").getMethod("setBackgroundColor", int.class).invoke(line, C_DIVIDER);
            u.add(parent, line, MATCH, 1f);
            return value;
        }

        /** 설정 tab shortcut: icon + label + trailing chevron (hint == null) or a short muted hint. */
        private static Object makeShortcutButton(U u, Object parent, String iconKey, int iconColor, String label,
                                                 String hint, boolean first, Runnable action) throws Exception {
            Object btn = u.ll(0, G_CV);
            u.bg(btn, C_BTN, C_BORDER_STRONG, 1f, 12f);
            u.pad(btn, 14f, 0f, 14f, 0f);
            u.add(btn, u.icon(iconKey, iconColor, 2f), 20f, 20f);
            u.add(btn, u.singleLine(u.text(label, 15f, C_TEXT, true)), 0f, WRAP, 1f, 10f, 0f, 8f, 0f);
            Object trailing;
            if (hint == null) {
                trailing = u.icon("chevron", C_FAINT, 2f);
                u.add(btn, trailing, 16f, 16f);
            } else {
                trailing = u.text(hint, 12f, C_MUTED, false);
                u.add(btn, trailing, WRAP, WRAP);
            }
            attachClickListener(btn, action);
            u.add(parent, btn, MATCH, 50f, 0f, 0f, first ? 0f : 8f, 0f, 0f);
            return trailing;
        }

        private static Object makeCard(U u, Object parent, float weight, boolean last) throws Exception {
            Object c = u.ll(1, 0);
            u.bg(c, C_CARD, C_BORDER, 1f, 18f);
            u.pad(c, 20f, 18f, 20f, 18f);
            u.add(parent, c, 0f, MATCH, weight, 0f, 0f, last ? 0f : 14f, 0f);
            return c;
        }

        private static void applyTab(U u, Dash d) throws Exception {
            boolean status = "status".equals(d.tab);
            styleSegment(u, d.tabStatus, status);
            styleSegment(u, d.tabSettings, !status);
            setVisible(d.statusBody, status);
            setVisible(d.settingsBody, !status);
        }

        private static void selectTabFromUi(String tab) {
            Dash d = dash;
            if (d == null || tab.equals(d.tab)) return;
            d.tab = tab;
            try {
                applyTab(new U(sysContext), d);
            } catch (Throwable t) {
                System.out.println("[CarrotBridge] Dashboard tab switch error: " + t);
            }
            actionBannerMsg = "";
            refreshOnUiThread();
        }

        private static Object buildDashboard(final Dash d) throws Exception {
            final U u = new U(sysContext);
            Method setBgColor = Class.forName("android.view.View").getMethod("setBackgroundColor", int.class);

            Object root = u.ll(1, 0);
            setBgColor.invoke(root, C_BG);
            u.pad(root, 18f, 14f, 18f, 16f);
            disableViewEffects(root, true);
            d.root = root;

            // ================= Slim Top Bar (34dp) =================
            Object top = u.ll(0, G_CV);
            u.add(root, top, MATCH, 34f, 0f, 0f, 0f, 0f, 12f);

            Object dotLogo = u.view();
            u.bg(dotLogo, C_ACCENT, C_ACCENT, 0f, 3f);
            u.add(top, dotLogo, 10f, 10f);
            u.add(top, u.text("CarrotNavi", 15f, C_TEXT, true), WRAP, WRAP, 0f, 9f, 0f, 0f, 0f);
            d.versionPill = u.text("v" + BRIDGE_VERSION, 12f, C_MUTED, false);
            u.add(top, d.versionPill, WRAP, WRAP, 0f, 8f, 0f, 0f, 0f);

            Object tabs = u.ll(0, G_CV);
            u.add(top, tabs, 180f, 30f, 0f, 14f, 0f, 0f, 0f);
            d.tabStatus = makeSegment(u, tabs, "타일 홈", 30f, 12.5f, true, new Runnable() {
                @Override
                public void run() {
                    selectTabFromUi("status");
                }
            });
            d.tabSettings = makeSegment(u, tabs, "무선 · 도구", 30f, 12.5f, false, new Runnable() {
                @Override
                public void run() {
                    selectTabFromUi("settings");
                }
            });

            // Compact dot status strip (shown automatically on 무선 · 도구 tab or narrow split mode)
            d.topDots = u.ll(0, G_CV);
            d.topDotComma = u.text("● .---", 12f, C_MUTED, true);
            u.add(d.topDots, d.topDotComma, WRAP, WRAP, 0f, 12f, 0f, 0f, 0f);
            d.topDotGps = u.text("● GPS -", 12f, C_MUTED, true);
            u.add(d.topDots, d.topDotGps, WRAP, WRAP, 0f, 10f, 0f, 0f, 0f);
            d.topDotRadio = u.text("● AP", 12f, C_INFO, true);
            u.add(d.topDots, d.topDotRadio, WRAP, WRAP, 0f, 10f, 0f, 0f, 0f);
            u.add(top, d.topDots, WRAP, WRAP);
            setVisible(d.topDots, false);

            d.messageText = u.singleLine(u.gravity(u.text("", 12.5f, C_INFO_TEXT, false), G_RIGHT_CV));
            u.add(top, d.messageText, 0f, WRAP, 1f, 12f, 0f, 12f, 0f);

            d.countdownBtn = u.ll(0, G_CENTER);
            u.bg(d.countdownBtn, C_INSET, C_BORDER_STRONG, 1f, 8f);
            u.pad(d.countdownBtn, 9f, 0f, 10f, 0f);
            d.countdownIcon = u.icon("pause", C_MUTED, 2.2f);
            u.add(d.countdownBtn, d.countdownIcon, 12f, 12f);
            d.countdownText = u.text("", 12.5f, C_TEXT_2, true);
            u.add(d.countdownBtn, d.countdownText, WRAP, WRAP, 0f, 5f, 0f, 0f, 0f);
            attachClickListener(d.countdownBtn, false, new Runnable() {
                @Override
                public void run() {
                    toggleAutoClosePauseFromUi();
                }
            });
            u.add(top, d.countdownBtn, WRAP, 30f, 0f, 0f, 0f, 8f, 0f);

            Object closeBtn = u.gravity(u.text("닫기", 13f, C_TEXT, true), G_CENTER);
            u.bg(closeBtn, C_INSET, C_BORDER_STRONG, 1f, 8f);
            attachClickListener(closeBtn, new Runnable() {
                @Override
                public void run() {
                    hide();
                }
            });
            u.add(top, closeBtn, 60f, 30f);

            // ================= TAB 1: 타일 홈 (Concept E Bento Grid, 1.5 : 0.98 : 0.80) =================
            d.statusBody = u.ll(0, 0);
            u.add(root, d.statusBody, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);

            // ---- Tile 1: Hero Speed + Road-Sign Event Spotlight ----
            d.heroTile = u.ll(1, 0);
            u.bg(d.heroTile, C_CARD, C_BORDER, 2f, 22f);
            u.pad(d.heroTile, 22f, 18f, 22f, 16f);
            u.add(d.statusBody, d.heroTile, 0f, MATCH, 1.5f, 0f, 0f, 12f, 0f);

            Object heroTop = u.ll(0, G_CV);
            d.roadSign = u.gravity(u.text("--", 29f, 0xFF111317, true), G_CENTER);
            u.bg(d.roadSign, C_WHITE, C_SIGN_BLUE, 8f, 38f);
            u.add(heroTop, d.roadSign, 76f, 76f);
            Object spdCol = u.ll(1, 0);
            d.roadLabel = u.singleLine(u.text("일반도로 · 순정 차속", 12f, C_MUTED, true));
            u.add(spdCol, d.roadLabel, MATCH, WRAP);
            Object spdRow = u.ll(0, 0x53);
            d.speedText = u.text("0", 54f, C_TEXT, true);
            u.add(spdRow, d.speedText, WRAP, WRAP);
            u.add(spdRow, u.text("km/h", 16f, C_MUTED, true), WRAP, WRAP, 0f, 6f, 0f, 0f, 6f);
            u.add(spdCol, spdRow, MATCH, WRAP, 0f, 0f, 2f, 0f, 0f);
            u.add(heroTop, spdCol, 0f, WRAP, 1f, 16f, 0f, 10f, 0f);
            d.eventPill = u.gravity(u.text("감시 중", 12.5f, C_INFO_TEXT, true), G_CENTER);
            u.bg(d.eventPill, 0xFF1E2A3B, 0xFF1E2A3B, 0f, 14f);
            u.pad(d.eventPill, 12f, 5f, 12f, 5f);
            u.add(heroTop, d.eventPill, WRAP, WRAP);
            u.add(d.heroTile, heroTop, MATCH, WRAP);

            Object heroDiv = u.view();
            setBgColor.invoke(heroDiv, 0xFF2E3138);
            u.add(d.heroTile, heroDiv, MATCH, 1f, 0f, 0f, 13f, 0f, 10f);

            // Idle Event Zone
            d.evZoneIdle = u.ll(0, G_CV);
            Object idleShield = createSignImageView(sysContext);
            setSignBitmap(idleShield, "idle", u.dp(76f));
            u.add(d.evZoneIdle, idleShield, 76f, 76f);
            Object idleCol = u.ll(1, 0);
            u.add(idleCol, u.text("전방 카메라 · 방지턱 없음", 21f, 0xFFE2E8F0, true), MATCH, WRAP);
            u.add(idleCol, u.text("감지 시 표지판 심볼과 빨간 제한속도 원으로 즉시 전환됩니다.", 13.5f, C_MUTED, false),
                    MATCH, WRAP, 0f, 0f, 4f, 0f, 0f);
            u.add(d.evZoneIdle, idleCol, 0f, WRAP, 1f, 18f, 0f, 0f, 0f);
            u.add(d.heroTile, d.evZoneIdle, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);

            // Active Event Zone (3 camera types / bump / school / section)
            d.evZoneActive = u.ll(0, G_CV);
            d.evSignImg = createSignImageView(sysContext);
            u.add(d.evZoneActive, d.evSignImg, 92f, 92f);
            Object evInfoCol = u.ll(1, 0);
            Object evHeadRow = u.ll(0, G_CV);
            d.evTitle = u.singleLine(u.text("", 21f, C_TEXT, true));
            u.add(evHeadRow, d.evTitle, WRAP, WRAP);
            d.evBadge = u.gravity(u.text("", 12f, C_ON_ACCENT, true), G_CENTER);
            u.pad(d.evBadge, 7f, 2f, 7f, 2f);
            u.add(evHeadRow, d.evBadge, WRAP, WRAP, 0f, 8f, 0f, 0f, 0f);
            u.add(evHeadRow, u.view(), 0f, 1f, 1f, 0f, 0f, 0f, 0f);
            d.evSecLimit = u.singleLine(u.text("", 14f, C_ACCENT, true));
            u.add(evHeadRow, d.evSecLimit, WRAP, WRAP);
            u.add(evInfoCol, evHeadRow, MATCH, WRAP);

            d.evDistRow = u.ll(0, 0x53);
            d.evMainNum = u.text("", 50f, 0xFFFFFFFF, true);
            u.add(d.evDistRow, d.evMainNum, WRAP, WRAP);
            d.evMainUnit = u.text("", 19f, C_TEXT_2, true);
            u.add(d.evDistRow, d.evMainUnit, WRAP, WRAP, 0f, 6f, 0f, 0f, 4f);
            u.add(d.evDistRow, u.view(), 0f, 1f, 1f, 0f, 0f, 0f, 0f);
            d.evExcess = u.text("", 13.5f, 0xFFF87171, true);
            u.add(d.evDistRow, d.evExcess, WRAP, WRAP, 0f, 0f, 0f, 0f, 6f);
            u.add(evInfoCol, d.evDistRow, MATCH, WRAP, 0f, 0f, 2f, 0f, 0f);

            d.evSecSectionStats = u.ll(0, 0);
            Object srCol = u.ll(1, 0);
            u.add(srCol, u.text("남은 거리", 12f, 0xFF8EA599, false), WRAP, WRAP);
            Object srRow = u.ll(0, 0x53);
            d.evSecRemain = u.text("-", 32f, C_TEXT, true);
            u.add(srRow, d.evSecRemain, WRAP, WRAP);
            d.evSecRemainUnit = u.text("", 15f, 0xFF9BB0A5, false);
            u.add(srRow, d.evSecRemainUnit, WRAP, WRAP, 0f, 4f, 0f, 0f, 3f);
            u.add(srCol, srRow, WRAP, WRAP, 0f, 0f, 2f, 0f, 0f);
            u.add(d.evSecSectionStats, srCol, 0f, WRAP, 1f, 0f, 0f, 10f, 0f);
            Object saCol = u.ll(1, 0);
            d.evSecAvgLabel = u.text("평균 속도", 12f, 0xFF8EA599, false);
            u.add(saCol, d.evSecAvgLabel, WRAP, WRAP);
            Object saRow = u.ll(0, 0x53);
            d.evSecAvg = u.text("-", 32f, C_OK, true);
            u.add(saRow, d.evSecAvg, WRAP, WRAP);
            u.add(saRow, u.text("km/h", 15f, 0xFF9BB0A5, false), WRAP, WRAP, 0f, 4f, 0f, 0f, 3f);
            u.add(saCol, saRow, WRAP, WRAP, 0f, 0f, 2f, 0f, 0f);
            u.add(d.evSecSectionStats, saCol, 0f, WRAP, 1f, 0f, 0f, 0f, 0f);
            u.add(evInfoCol, d.evSecSectionStats, MATCH, WRAP, 0f, 0f, 6f, 0f, 0f);
            setVisible(d.evSecSectionStats, false);

            d.evBarWrap = u.ll(1, 0);
            Object[] evBar = makeBar(u, d.evBarWrap, 10f, C_WARN, 8f);
            d.evBarFill = evBar[0];
            d.evBarRest = evBar[1];
            u.add(evInfoCol, d.evBarWrap, MATCH, WRAP);

            u.add(d.evZoneActive, evInfoCol, 0f, WRAP, 1f, 18f, 0f, 0f, 0f);
            u.add(d.heroTile, d.evZoneActive, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);
            setVisible(d.evZoneActive, false);

            // Secondary simultaneous event bar (e.g., bump + camera at the same time)
            d.evSecStrip = u.ll(0, G_CV);
            u.bg(d.evSecStrip, 0xFF2A2113, C_BUMP_YELLOW_DARK, 1.5f, 12f);
            u.pad(d.evSecStrip, 10f, 6f, 14f, 6f);
            d.evSecIcon = createSignImageView(sysContext);
            u.add(d.evSecStrip, d.evSecIcon, 30f, 30f);
            d.evSecText = u.singleLine(u.text("", 14f, 0xFFFEF08A, true));
            u.add(d.evSecStrip, d.evSecText, 0f, WRAP, 1f, 8f, 0f, 8f, 0f);
            d.evSecDist = u.text("", 16f, 0xFFFDE047, true);
            u.add(d.evSecStrip, d.evSecDist, WRAP, WRAP);
            u.add(d.heroTile, d.evSecStrip, MATCH, WRAP, 0f, 0f, 8f, 0f, 0f);
            setVisible(d.evSecStrip, false);

            Object heroFoot = u.ll(0, G_CV);
            d.heroRouteText = u.singleLine(u.text("경로 안내 없음 · 단속/방지턱 5Hz 전송", 12f, 0xFF7E7A72, false));
            u.add(heroFoot, d.heroRouteText, 0f, WRAP, 1f, 0f, 0f, 8f, 0f);
            d.heroCodeText = u.text("nSdiType=-1", 12f, 0xFF7E7A72, false);
            u.add(heroFoot, d.heroCodeText, WRAP, WRAP);
            u.add(d.heroTile, heroFoot, MATCH, WRAP, 0f, 0f, 10f, 0f, 0f);

            // ---- Tile 2: Middle Direct-Action Stack (0.98) ----
            Object midCol = u.ll(1, 0);
            u.add(d.statusBody, midCol, 0f, MATCH, 0.98f, 0f, 0f, 12f, 0f);

            Object toggleRow = u.ll(0, 0);
            u.add(midCol, toggleRow, MATCH, 0f, 1f, 0f, 0f, 0f, 12f);

            d.txTile = u.ll(1, 0);
            u.bg(d.txTile, C_CARD, C_BORDER, 1f, 20f);
            u.pad(d.txTile, 16f, 15f, 16f, 15f);
            u.add(d.txTile, u.text("콤마 전송", 12f, C_MUTED, true), WRAP, WRAP);
            u.vSpacer(d.txTile);
            d.txVal = u.text("ON", 28f, C_OK, true);
            u.add(d.txTile, d.txVal, WRAP, WRAP);
            u.vSpacer(d.txTile);
            d.txSub = u.singleLine(u.text("-", 12f, C_FAINT, false));
            u.add(d.txTile, d.txSub, MATCH, WRAP);
            attachClickListener(d.txTile, new Runnable() {
                @Override
                public void run() {
                    toggleCommaTxFromUi();
                }
            });
            u.add(toggleRow, d.txTile, 0f, MATCH, 1f, 0f, 0f, 6f, 0f);

            d.secTile = u.ll(1, 0);
            u.bg(d.secTile, C_CARD, C_BORDER, 1f, 20f);
            u.pad(d.secTile, 16f, 15f, 16f, 15f);
            u.add(d.secTile, u.text("탄력제어", 12f, C_MUTED, true), WRAP, WRAP);
            u.vSpacer(d.secTile);
            d.secVal = u.text("OFF", 28f, C_MUTED, true);
            u.add(d.secTile, d.secVal, WRAP, WRAP);
            u.vSpacer(d.secTile);
            d.secSub = u.singleLine(u.text("적용율 100%", 12f, C_FAINT, false));
            u.add(d.secTile, d.secSub, MATCH, WRAP);
            attachClickListener(d.secTile, new Runnable() {
                @Override
                public void run() {
                    toggleSectionAvgControlFromUi();
                }
            });
            u.add(toggleRow, d.secTile, 0f, MATCH, 1f, 6f, 0f, 0f, 0f);

            // Speed Bump Fallback Distance Tile (stepper + 1-tap presets!)
            d.bumpTile = u.ll(1, 0);
            u.bg(d.bumpTile, C_BUMP_BG, C_BUMP_BORDER, 1.5f, 20f);
            u.pad(d.bumpTile, 16f, 14f, 16f, 14f);
            Object btHead = u.ll(0, G_CV);
            u.add(btHead, u.text("방지턱 예상 거리", 12.5f, C_ACCENT, true), 0f, WRAP, 1f, 0f, 0f, 0f, 0f);
            d.bumpTileBadge = u.text("클수록 늦게 감속", 11.5f, 0xFFA79578, true);
            u.add(btHead, d.bumpTileBadge, WRAP, WRAP);
            u.add(d.bumpTile, btHead, MATCH, WRAP);
            u.vSpacer(d.bumpTile);

            Object stepRow = u.ll(0, G_CV);
            Object bumpMinus = u.gravity(u.text("−", 24f, C_TEXT, true), G_CENTER);
            u.bg(bumpMinus, C_BUMP_BTN, 0xFF594429, 1f, 12f);
            attachClickListener(bumpMinus, new Runnable() {
                @Override
                public void run() {
                    adjustBumpFallbackDistFromUi(-BUMP_FALLBACK_STEP_M);
                }
            });
            u.add(stepRow, bumpMinus, 48f, 44f);
            d.bumpDistVal = u.gravity(u.text(bumpFallbackStartDistM + "m", 38f, C_TEXT, true), G_CENTER);
            u.add(stepRow, d.bumpDistVal, 0f, WRAP, 1f, 0f, 0f, 0f, 0f);
            Object bumpPlus = u.gravity(u.text("+", 24f, C_TEXT, true), G_CENTER);
            u.bg(bumpPlus, C_BUMP_BTN, 0xFF594429, 1f, 12f);
            attachClickListener(bumpPlus, new Runnable() {
                @Override
                public void run() {
                    adjustBumpFallbackDistFromUi(BUMP_FALLBACK_STEP_M);
                }
            });
            u.add(stepRow, bumpPlus, 48f, 44f);
            u.add(d.bumpTile, stepRow, MATCH, WRAP);
            u.vSpacer(d.bumpTile);

            Object presetRow = u.ll(0, G_CV);
            for (int i = 0; i < BUMP_PRESETS_M.length; i++) {
                final int presetVal = BUMP_PRESETS_M[i];
                Object pb = u.gravity(u.text(String.valueOf(presetVal), 12f, 0xFFC9B99F, true), G_CENTER);
                u.bg(pb, 0xFF2C261D, C_BUMP_BORDER, 1f, 6f);
                attachClickListener(pb, new Runnable() {
                    @Override
                    public void run() {
                        setBumpFallbackDistFromUi(presetVal);
                    }
                });
                u.add(presetRow, pb, 0f, 28f, 1f, i == 0 ? 0f : 5f, 0f, 0f, 0f);
                d.bumpPresetBtns[i] = pb;
            }
            u.add(d.bumpTile, presetRow, MATCH, WRAP);
            u.add(midCol, d.bumpTile, MATCH, 0f, 1.12f, 0f, 0f, 0f, 0f);

            // ---- Tile 3: Right GPS & Wireless Summary (0.80, auto-hidden on narrow split width) ----
            d.rightCol = u.ll(1, 0);
            u.add(d.statusBody, d.rightCol, 0f, MATCH, 0.8f, 0f, 0f, 0f, 0f);

            Object gpsTile = u.ll(1, 0);
            u.bg(gpsTile, C_CARD, C_BORDER, 1f, 20f);
            u.pad(gpsTile, 16f, 15f, 16f, 15f);
            u.add(gpsTile, u.text("차량 GPS", 12f, C_MUTED, true), WRAP, WRAP);
            u.vSpacer(gpsTile);
            d.gpsTileValue = u.singleLine(u.text("대기 중", 24f, C_OK, true));
            u.add(gpsTile, d.gpsTileValue, MATCH, WRAP);
            u.vSpacer(gpsTile);
            d.gpsTileSub = u.singleLine(u.text("위성 신호 대기 중", 12f, C_MUTED, false));
            u.add(gpsTile, d.gpsTileSub, MATCH, WRAP);
            Object[] gpsBar = makeBar(u, gpsTile, 6f, C_OK, 6f);
            d.gpsMeterFill = gpsBar[0];
            d.gpsMeterRest = gpsBar[1];
            u.add(d.rightCol, gpsTile, MATCH, 0f, 1f, 0f, 0f, 0f, 12f);

            Object radioTile = u.ll(1, 0);
            u.bg(radioTile, C_CARD, C_BORDER, 1f, 20f);
            u.pad(radioTile, 16f, 15f, 16f, 15f);
            d.radioTileLabel = u.singleLine(u.text("무선", 12f, C_MUTED, true));
            u.add(radioTile, d.radioTileLabel, MATCH, WRAP);
            u.vSpacer(radioTile);
            d.radioTileValue = u.singleLine(u.text("확인 중", 21f, C_TEXT, true));
            u.add(radioTile, d.radioTileValue, MATCH, WRAP);
            d.radioTileSub = u.singleLine(u.text("-", 12f, C_MUTED, false));
            u.add(radioTile, d.radioTileSub, MATCH, WRAP, 0f, 0f, 3f, 0f, 0f);
            u.vSpacer(radioTile);
            u.add(radioTile, u.text("설정 · 업데이트 · 덤프 ›", 12f, C_ACCENT, true), WRAP, WRAP);
            attachClickListener(radioTile, new Runnable() {
                @Override
                public void run() {
                    selectTabFromUi("settings");
                }
            });
            u.add(d.rightCol, radioTile, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);

            // ================= TAB 2: 무선 · 도구 (2-column Concept E layout, ZERO overflow) =================
            d.settingsBody = u.ll(0, 0);
            u.add(root, d.settingsBody, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);

            Object cfgLeft = u.ll(1, 0);
            u.bg(cfgLeft, C_CARD, C_BORDER, 1f, 22f);
            u.pad(cfgLeft, 22f, 20f, 22f, 20f);
            u.add(cfgLeft, u.text("부팅 시 무선 모드", 13f, C_ACCENT, true), WRAP, WRAP);
            Object segGroup = u.ll(0, 0);
            u.add(cfgLeft, segGroup, MATCH, WRAP, 0f, 0f, 10f, 0f, 0f);
            d.segAp = makeSegment(u, segGroup, "핫스팟(AP)", 56f, 15.5f, true, new Runnable() {
                @Override
                public void run() {
                    setBootWirelessModeFromUi("ap");
                }
            });
            d.segWifi = makeSegment(u, segGroup, "WiFi(Client)", 56f, 15.5f, false, new Runnable() {
                @Override
                public void run() {
                    setBootWirelessModeFromUi("wifi");
                }
            });
            d.segOff = makeSegment(u, segGroup, "끄기(수동)", 56f, 15.5f, false, new Runnable() {
                @Override
                public void run() {
                    setBootWirelessModeFromUi("off");
                }
            });
            d.modeDesc = u.text("", 13f, C_MUTED, false);
            u.add(cfgLeft, d.modeDesc, MATCH, WRAP, 0f, 0f, 10f, 0f, 0f);
            u.vSpacer(cfgLeft);

            u.add(cfgLeft, u.text("바로가기 · 도구", 13f, C_ACCENT, true), WRAP, WRAP, 0f, 0f, 0f, 0f, 10f);
            Object scRow1 = u.ll(0, 0);
            makeToolTile(u, scRow1, "핫스팟(AP) 설정", C_TEXT, null, true, new Runnable() {
                @Override
                public void run() {
                    openHotspotSettingsFromUi();
                }
            });
            makeToolTile(u, scRow1, "WiFi(Client) 설정", C_TEXT, null, false, new Runnable() {
                @Override
                public void run() {
                    openWifiClientSettingsFromUi();
                }
            });
            u.add(cfgLeft, scRow1, MATCH, 56f, 0f, 0f, 0f, 0f, 8f);

            Object scRow2 = u.ll(0, 0);
            makeToolTile(u, scRow2, "엔지니어링 WiFi", C_TEXT, null, true, new Runnable() {
                @Override
                public void run() {
                    openEngineeringWifiFromUi();
                }
            });
            d.updateHint = makeToolTile(u, scRow2, "업데이트 확인", C_OK, "v" + BRIDGE_VERSION, false, new Runnable() {
                @Override
                public void run() {
                    triggerManualUpdateFromUi();
                }
            });
            u.add(cfgLeft, scRow2, MATCH, 56f, 0f, 0f, 0f, 0f, 8f);

            Object dumpRow = u.ll(0, G_CV);
            u.bg(dumpRow, C_BTN, C_BORDER_STRONG, 1f, 12f);
            u.pad(dumpRow, 16f, 0f, 14f, 0f);
            u.add(dumpRow, u.text("TBT 정밀 덤프", 14.5f, C_TEXT, true), 0f, WRAP, 1f, 0f, 0f, 0f, 0f);
            Object dumpBadge = u.gravity(u.text("USB 저장", 12f, C_VIOLET, true), G_CENTER);
            u.bg(dumpBadge, 0xFF1D1930, 0xFF3A3060, 1f, 7f);
            u.pad(dumpBadge, 10f, 4f, 10f, 4f);
            u.add(dumpRow, dumpBadge, WRAP, WRAP);
            attachClickListener(dumpRow, new Runnable() {
                @Override
                public void run() {
                    triggerManualDumpFromUi();
                }
            });
            u.add(cfgLeft, dumpRow, MATCH, 52f);
            u.add(d.settingsBody, cfgLeft, 0f, MATCH, 0.96f, 0f, 0f, 12f, 0f);

            // Right Diagnostics Card (11 hairline rows, fits comfortably inside 404dp)
            Object cfgRight = u.ll(1, 0);
            u.bg(cfgRight, C_CARD, C_BORDER, 1f, 22f);
            u.pad(cfgRight, 22f, 18f, 22f, 14f);
            u.add(cfgRight, u.text("네트워크 · 센서 점검", 13f, C_ACCENT, true), WRAP, WRAP, 0f, 0f, 0f, 0f, 6f);
            d.diagIp = makeDiagRow(u, cfgRight, "이 기기 IP");
            setTextColor(d.diagIp, C_INFO_TEXT);
            setBold(d.diagIp, true);
            d.diagComma = makeDiagRow(u, cfgRight, "콤마 기기");
            d.diagTargets = makeDiagRow(u, cfgRight, "전송 대상");
            d.diagRoute = makeDiagRow(u, cfgRight, "경로 전송 (TCP 7709)");
            d.diagGpsStatus = makeDiagRow(u, cfgRight, "GPS 상태");
            d.diagGpsPos = makeDiagRow(u, cfgRight, "GPS 위치");
            d.diagRadio = makeDiagRow(u, cfgRight, "무선 상태");
            d.diagBridge = makeDiagRow(u, cfgRight, "브릿지");
            d.diagCpu = makeDiagRow(u, cfgRight, "CPU");
            d.diagRam = makeDiagRow(u, cfgRight, "RAM");
            d.diagBump = makeDiagRow(u, cfgRight, "방지턱 예상 거리");
            setTextColor(d.diagBump, C_ACCENT);
            setBold(d.diagBump, true);
            u.add(d.settingsBody, cfgRight, 0f, MATCH, 1.14f, 0f, 0f, 0f, 0f);

            styleSegment(u, d.segAp, false);
            styleSegment(u, d.segWifi, false);
            styleSegment(u, d.segOff, false);
            d.tab = "status";
            applyTab(u, d);
            return root;
        }

        private static Object makeToolTile(U u, Object parent, String label, int labelColor, String sub,
                                           boolean first, Runnable action) throws Exception {
            Object btn = u.ll(1, G_CENTER);
            u.bg(btn, C_BTN, C_BORDER_STRONG, 1f, 12f);
            Object tv = u.singleLine(u.text(label, 14f, labelColor, true));
            u.add(btn, tv, WRAP, WRAP);
            Object trailing = tv;
            if (sub != null) {
                trailing = u.text(sub, 11.5f, C_MUTED, false);
                u.add(btn, trailing, WRAP, WRAP, 0f, 0f, 2f, 0f, 0f);
            }
            attachClickListener(btn, action);
            u.add(parent, btn, 0f, MATCH, 1f, first ? 0f : 8f, 0f, 0f, 0f);
            return trailing;
        }

        private static final int[] OVERLAY_WINDOW_TYPES = new int[]{2020, 2008, 2009, 2005};

        private static void attachViewToWindowManager(Object candidateRoot, String title, int wtype) throws Exception {
            Class<?> viewCls = Class.forName("android.view.View");
            Class<?> vgLpCls = Class.forName("android.view.ViewGroup$LayoutParams");
            Class<?> wmLpCls = Class.forName("android.view.WindowManager$LayoutParams");
            Class<?> vmCls = Class.forName("android.view.ViewManager");
            // FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_KEEP_SCREEN_ON | FLAG_LAYOUT_IN_SCREEN | FLAG_FULLSCREEN
            int flags = 0x00000008 | 0x00000020 | 0x00000080 | 0x00000100 | 0x00000400;
            Constructor<?> wmLpCtor = wmLpCls.getConstructor(int.class, int.class, int.class, int.class, int.class);
            Method addViewMethod = vmCls.getMethod("addView", viewCls, vgLpCls);
            Object wmLp = wmLpCtor.newInstance(-1, -1, wtype, flags, -3);
            wmLpCls.getField("gravity").setInt(wmLp, 0x33); // TOP | LEFT
            wmLpCls.getMethod("setTitle", CharSequence.class).invoke(wmLp, title);
            addViewMethod.invoke(windowManager, candidateRoot, wmLp);

            // Disable ViewRootImpl sound effects (mMediaDisabled = true) so ViewRootImpl.playSoundEffect()
            // never queries Settings.System.getInt -> SecurityException in standalone app_process.
            try {
                Object vri = viewCls.getMethod("getViewRootImpl").invoke(candidateRoot);
                if (vri != null) {
                    java.lang.reflect.Field fMedia = vri.getClass().getDeclaredField("mMediaDisabled");
                    fMedia.setAccessible(true);
                    fMedia.setBoolean(vri, true);
                }
            } catch (Throwable ignored) {
            }
        }

        private static void detachOverlayRootView(Object oldRoot) {
            try {
                if (oldRoot != null && windowManager != null) {
                    Class<?> viewCls = Class.forName("android.view.View");
                    Class<?> vmCls = Class.forName("android.view.ViewManager");
                    try {
                        viewCls.getMethod("setVisibility", int.class).invoke(oldRoot, 8); // View.GONE
                    } catch (Throwable ignored) {
                    }
                    try {
                        vmCls.getMethod("removeView", viewCls).invoke(windowManager, oldRoot);
                    } catch (Throwable t) {
                        windowManager.getClass().getMethod("removeViewImmediate", viewCls).invoke(windowManager, oldRoot);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private static void showOnUiThread() {
            try {
                if (!ensureUiContextOnUiThread()) {
                    System.out.println("[CarrotBridge] StatusDashboardOverlay show skipped: UI context unavailable");
                    return;
                }
                if (updatePopupVisible || updatePopupRootView != null) {
                    hideUpdatePopupOnUiThread();
                }
                if (isVisible && rootOverlayView != null) {
                    if (!autoClosePaused) {
                        shownAtMs = System.currentTimeMillis();
                    }
                    refreshOnUiThread();
                    return;
                }

                Class<?> viewCls = Class.forName("android.view.View");
                for (int wtype : OVERLAY_WINDOW_TYPES) {
                    Dash built = new Dash();
                    try {
                        // Build a fresh view tree per candidate so a failed addView never leaves a poisoned View in WindowManagerGlobal.mViews
                        Object candidateRoot = buildDashboard(built);
                        attachViewToWindowManager(candidateRoot, "CarrotNaviStatusOverlay", wtype);

                        rootOverlayView = candidateRoot;
                        dash = built;
                        isVisible = true;
                        resetAutoCloseState(System.currentTimeMillis());
                        System.out.println("[CarrotBridge] StatusDashboardOverlay displayed full-screen (windowType=" + wtype + ")");
                        refreshOnUiThread();
                        break;
                    } catch (Throwable t) {
                        Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                        System.out.println("[CarrotBridge] addView(wtype=" + wtype + ") failed: " + cause);
                        if (built.root != null) {
                            try {
                                windowManager.getClass().getMethod("removeViewImmediate", viewCls).invoke(windowManager, built.root);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("[CarrotBridge] StatusDashboardOverlay show error: " + t.getMessage());
            }
        }

        private static void hideOnUiThread() {
            Object oldRoot = rootOverlayView;
            rootOverlayView = null;
            dash = null;
            isVisible = false;
            resetAutoCloseState(0L);
            removeCallbacksFromUi(REFRESH_TASK);
            detachOverlayRootView(oldRoot);
        }

        private static final Runnable UPDATE_POPUP_REFRESH_TASK = new Runnable() {
            @Override
            public void run() {
                refreshUpdatePopupOnUiThread();
            }
        };

        public static void showUpdatePopup(final UpdatePopupInfo info) {
            if (info == null) return;
            postToUi(new Runnable() {
                @Override
                public void run() {
                    showUpdatePopupOnUiThread(info, 0);
                }
            });
        }

        public static void showUpdatePopupDelayed(final UpdatePopupInfo info, final long delayMs) {
            if (info == null) return;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    if (delayMs > 0L) {
                        try { Thread.sleep(delayMs); } catch (InterruptedException ignored) {}
                    }
                    int waitHandler = 0;
                    while (uiHandler == null && waitHandler < 15) {
                        waitHandler++;
                        try { Thread.sleep(1000L); } catch (InterruptedException ignored) {}
                    }
                    if (uiHandler == null) return;
                    postToUi(new Runnable() {
                        @Override
                        public void run() {
                            showUpdatePopupOnUiThread(info, 0);
                        }
                    });
                }
            }, "CarrotUpdatePopupStarter");
            t.setDaemon(true);
            t.start();
        }

        public static void hideUpdatePopup() {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    hideUpdatePopupOnUiThread();
                }
            });
        }

        private static void toggleUpdatePopupPauseFromUi() {
            long now = System.currentTimeMillis();
            if (!updatePopupPaused) {
                updatePopupRemainMs = Math.max(1000L, Math.min(UPDATE_POPUP_AUTO_CLOSE_MS,
                        UPDATE_POPUP_AUTO_CLOSE_MS - Math.max(0L, now - updatePopupShownAtMs)));
                updatePopupPaused = true;
            } else {
                long rem = Math.max(1000L, Math.min(UPDATE_POPUP_AUTO_CLOSE_MS, updatePopupRemainMs));
                updatePopupShownAtMs = now - (UPDATE_POPUP_AUTO_CLOSE_MS - rem);
                updatePopupPaused = false;
            }
            refreshUpdatePopupOnUiThread();
        }

        private static Object buildUpdatePopupView(final UpdatePopupInfo info, final Object[] refs) throws Exception {
            final U u = new U(sysContext);
            Class<?> ctxCls = Class.forName("android.content.Context");
            Class<?> viewCls = Class.forName("android.view.View");
            Class<?> vgCls = Class.forName("android.view.ViewGroup");
            Class<?> vgLpCls = Class.forName("android.view.ViewGroup$LayoutParams");
            Class<?> flCls = Class.forName("android.widget.FrameLayout");
            Class<?> flLpCls = Class.forName("android.widget.FrameLayout$LayoutParams");
            Class<?> svCls = Class.forName("android.widget.ScrollView");
            Method setBgColor = viewCls.getMethod("setBackgroundColor", int.class);
            Method flAddView = vgCls.getMethod("addView", viewCls, vgLpCls);

            Object root = flCls.getConstructor(ctxCls).newInstance(sysContext);
            disableViewEffects(root, true);

            // Child 0: dimmed backdrop (tapping outside closes popup)
            Object backdrop = u.view();
            setBgColor.invoke(backdrop, 0xAA050A14);
            attachPopupClickListener(backdrop, new Runnable() {
                @Override
                public void run() {
                    hideUpdatePopupOnUiThread();
                }
            });
            flAddView.invoke(root, backdrop, flLpCls.getConstructor(int.class, int.class).newInstance(-1, -1));

            // Child 1: centered modal card (780dp x 376dp)
            Object card = u.ll(1, 0);
            u.bg(card, C_CARD, C_BORDER_STRONG, 1.5f, 20f);
            u.pad(card, 24f, 20f, 24f, 18f);
            attachTouchSwallowListener(card);

            // Header row
            Object header = u.ll(0, G_CV);
            Object iconPill = u.ll(0, G_CENTER);
            u.bg(iconPill, 0xFF132B24, C_OK, 1f, 10f);
            u.add(iconPill, u.icon("download", C_OK, 2.2f), 20f, 20f);
            u.add(header, iconPill, 36f, 36f);
            u.add(header, u.text(info.title, 21f, C_WHITE, true), WRAP, WRAP, 0f, 12f, 0f, 0f, 0f);
            if (!info.versionBadge.isEmpty()) {
                Object verBadge = u.gravity(u.text(info.versionBadge, 13f, C_ON_ACCENT, true), G_CENTER);
                u.bg(verBadge, C_ACCENT, C_ACCENT, 0f, 14f);
                u.pad(verBadge, 12f, 0f, 12f, 0f);
                u.add(header, verBadge, WRAP, 28f, 0f, 12f, 0f, 0f, 0f);
            }
            u.add(header, u.view(), 0f, 1f, 1f, 0f, 0f, 0f, 0f);

            Object cdBtn = u.ll(0, G_CENTER);
            u.bg(cdBtn, C_BTN, C_BORDER_STRONG, 1f, 11f);
            u.pad(cdBtn, 10f, 0f, 12f, 0f);
            Object cdIcon = u.icon("pause", C_MUTED, 2.2f);
            u.add(cdBtn, cdIcon, 13f, 13f);
            Object cdText = u.text("", 13f, C_TEXT_2, true);
            u.add(cdBtn, cdText, WRAP, WRAP, 0f, 6f, 0f, 0f, 0f);
            attachPopupClickListener(cdBtn, new Runnable() {
                @Override
                public void run() {
                    toggleUpdatePopupPauseFromUi();
                }
            });
            u.add(header, cdBtn, WRAP, 36f);

            Object closeBtn = u.ll(0, G_CENTER);
            u.bg(closeBtn, C_BTN, C_BORDER_STRONG, 1f, 10f);
            u.add(closeBtn, u.icon("close", C_TEXT, 2.2f), 18f, 18f);
            attachPopupClickListener(closeBtn, new Runnable() {
                @Override
                public void run() {
                    hideUpdatePopupOnUiThread();
                }
            });
            u.add(header, closeBtn, 36f, 36f, 0f, 10f, 0f, 0f, 0f);
            u.add(card, header, MATCH, WRAP);

            if (!info.subtitle.isEmpty()) {
                u.add(card, u.text(info.subtitle, 14f, C_MUTED, false), MATCH, WRAP, 0f, 0f, 8f, 0f, 0f);
            }

            Object div = u.view();
            setBgColor.invoke(div, C_DIVIDER);
            u.add(card, div, MATCH, 1f, 0f, 0f, 12f, 0f, 12f);

            // Scrollable notes container inside C_INSET
            Object inset = u.ll(1, 0);
            u.bg(inset, C_INSET, C_BORDER, 1f, 12f);
            u.pad(inset, 18f, 12f, 18f, 12f);
            Object sv = svCls.getConstructor(ctxCls).newInstance(sysContext);
            disableViewEffects(sv, false);
            try {
                viewCls.getMethod("setOverScrollMode", int.class).invoke(sv, 2); // OVER_SCROLL_NEVER
            } catch (Throwable ignored) {
            }
            Object list = u.ll(1, 0);
            Method setLineSpacing = u.tvCls.getMethod("setLineSpacing", float.class, float.class);
            String[] lines = info.notes.split("\\r?\\n");
            boolean firstRow = true;
            for (String rawLine : lines) {
                if (rawLine == null) continue;
                String trimmed = rawLine.trim();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
                    String secTitle = trimmed.substring(1, trimmed.length() - 1);
                    int secColor = secTitle.contains("수정") ? C_ACCENT : C_OK;
                    Object rowTv = u.text(secTitle, 13f, secColor, true);
                    u.add(list, rowTv, MATCH, WRAP, 0f, 0f, firstRow ? 0f : 10f, 0f, 4f);
                } else if (trimmed.startsWith("• ")) {
                    Object rowTv = u.text(trimmed, 16f, C_TEXT, true);
                    setLineSpacing.invoke(rowTv, (float) u.dp(4f), 1.15f);
                    u.add(list, rowTv, MATCH, WRAP, 0f, 0f, firstRow ? 0f : 5f, 0f, 0f);
                } else if (rawLine.startsWith("  - ") || trimmed.startsWith("- ")) {
                    String body = trimmed.startsWith("- ") ? ("- " + trimmed.substring(2).trim()) : trimmed;
                    Object rowTv = u.text(body, 14f, C_TEXT_2, false);
                    setLineSpacing.invoke(rowTv, (float) u.dp(3f), 1.15f);
                    u.add(list, rowTv, MATCH, WRAP, 0f, 16f, 3f, 0f, 0f);
                } else {
                    Object rowTv = u.text(trimmed, 15f, C_TEXT_2, false);
                    setLineSpacing.invoke(rowTv, (float) u.dp(3f), 1.15f);
                    u.add(list, rowTv, MATCH, WRAP, 0f, 0f, firstRow ? 0f : 3f, 0f, 0f);
                }
                firstRow = false;
            }
            vgCls.getMethod("addView", viewCls, vgLpCls).invoke(
                    sv, list, vgLpCls.getConstructor(int.class, int.class).newInstance(-1, -2));
            u.add(inset, sv, MATCH, MATCH);
            u.add(card, inset, MATCH, 0f, 1f, 0f, 0f, 0f, 0f);

            // Footer row
            Object footer = u.ll(0, G_CV);
            u.add(footer, u.text("바깥 영역을 누르거나 시간이 지나면 자동으로 닫힙니다", 13f, C_FAINT, false),
                    0f, WRAP, 1f, 0f, 0f, 12f, 0f);

            Object dashBtn = u.ll(0, G_CENTER);
            u.bg(dashBtn, C_BTN, C_BORDER_STRONG, 1f, 10f);
            u.pad(dashBtn, 16f, 0f, 16f, 0f);
            u.add(dashBtn, u.text("대시보드 열기", 15f, C_TEXT, true), WRAP, WRAP);
            attachPopupClickListener(dashBtn, new Runnable() {
                @Override
                public void run() {
                    hideUpdatePopupOnUiThread();
                    showOnUiThread();
                }
            });
            u.add(footer, dashBtn, WRAP, 42f);

            Object okBtn = u.ll(0, G_CENTER);
            u.bg(okBtn, C_ACCENT, C_ACCENT, 0f, 10f);
            u.add(okBtn, u.text("확인", 15f, C_ON_ACCENT, true), WRAP, WRAP);
            attachPopupClickListener(okBtn, new Runnable() {
                @Override
                public void run() {
                    hideUpdatePopupOnUiThread();
                }
            });
            u.add(footer, okBtn, 110f, 42f, 0f, 10f, 0f, 0f, 0f);
            u.add(card, footer, MATCH, WRAP, 0f, 0f, 14f, 0f, 0f);

            Object cardLp = flLpCls.getConstructor(int.class, int.class, int.class)
                    .newInstance(u.dp(780f), u.dp(376f), G_CENTER);
            flAddView.invoke(root, card, cardLp);

            refs[0] = cdBtn;
            refs[1] = cdIcon;
            refs[2] = cdText;
            return root;
        }

        private static void showUpdatePopupOnUiThread(final UpdatePopupInfo info, final int attempt) {
            try {
                if (!ensureUiContextOnUiThread()) {
                    if (attempt < 15) {
                        postDelayedToUi(new Runnable() {
                            @Override
                            public void run() {
                                showUpdatePopupOnUiThread(info, attempt + 1);
                            }
                        }, 1000L);
                    } else {
                        System.out.println("[CarrotBridge] UpdatePopup skipped: UI context unavailable after retries");
                    }
                    return;
                }
                if (isVisible || rootOverlayView != null) {
                    hideOnUiThread();
                }
                if (updatePopupVisible || updatePopupRootView != null) {
                    hideUpdatePopupOnUiThread();
                }

                Class<?> viewCls = Class.forName("android.view.View");
                for (int wtype : OVERLAY_WINDOW_TYPES) {
                    Object[] refs = new Object[3];
                    Object candidateRoot = null;
                    try {
                        candidateRoot = buildUpdatePopupView(info, refs);
                        attachViewToWindowManager(candidateRoot, "CarrotNaviUpdatePopup", wtype);

                        updatePopupRootView = candidateRoot;
                        updatePopupCountdownBtn = refs[0];
                        updatePopupCountdownIcon = refs[1];
                        updatePopupCountdownText = refs[2];
                        updatePopupVisible = true;
                        updatePopupShownAtMs = System.currentTimeMillis();
                        updatePopupPaused = false;
                        updatePopupRemainMs = UPDATE_POPUP_AUTO_CLOSE_MS;
                        updatePopupPausedStyleState = -1;
                        System.out.println("[CarrotBridge] UpdatePopup displayed (version=" + info.versionBadge + ", windowType=" + wtype + ")");
                        refreshUpdatePopupOnUiThread();
                        break;
                    } catch (Throwable t) {
                        Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                        System.out.println("[CarrotBridge] UpdatePopup addView(wtype=" + wtype + ") failed: " + cause);
                        if (candidateRoot != null) {
                            try {
                                windowManager.getClass().getMethod("removeViewImmediate", viewCls).invoke(windowManager, candidateRoot);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("[CarrotBridge] UpdatePopup show error: " + t.getMessage());
            }
        }

        private static void refreshUpdatePopupOnUiThread() {
            if (!updatePopupVisible || updatePopupRootView == null) return;
            removeCallbacksFromUi(UPDATE_POPUP_REFRESH_TASK);
            long now = System.currentTimeMillis();
            if (shouldAutoCloseUpdatePopup(updatePopupShownAtMs, updatePopupPaused, now)) {
                hideUpdatePopupOnUiThread();
                return;
            }
            try {
                U u = new U(sysContext);
                int wantedStyle = updatePopupPaused ? 1 : 0;
                if (updatePopupPausedStyleState != wantedStyle && updatePopupCountdownBtn != null) {
                    if (updatePopupPaused) {
                        u.bg(updatePopupCountdownBtn, C_PAUSE_BG, C_WARN, 1f, 11f);
                        setIconDrawable(updatePopupCountdownIcon, "play", C_WARN, 2.2f);
                        setTextColor(updatePopupCountdownText, C_WARN);
                    } else {
                        u.bg(updatePopupCountdownBtn, C_BTN, C_BORDER_STRONG, 1f, 11f);
                        setIconDrawable(updatePopupCountdownIcon, "pause", C_MUTED, 2.2f);
                        setTextColor(updatePopupCountdownText, C_TEXT_2);
                    }
                    updatePopupPausedStyleState = wantedStyle;
                }
                if (updatePopupCountdownText != null) {
                    setTextIfChanged(updatePopupCountdownText, formatUpdatePopupCountdownText(
                            updatePopupShownAtMs, updatePopupPaused, updatePopupRemainMs, now));
                }
            } catch (Throwable ignored) {
            }
            postDelayedToUi(UPDATE_POPUP_REFRESH_TASK, 500L);
        }

        private static void hideUpdatePopupOnUiThread() {
            Object oldRoot = updatePopupRootView;
            updatePopupRootView = null;
            updatePopupCountdownBtn = null;
            updatePopupCountdownIcon = null;
            updatePopupCountdownText = null;
            updatePopupVisible = false;
            updatePopupShownAtMs = 0L;
            updatePopupPaused = false;
            updatePopupRemainMs = UPDATE_POPUP_AUTO_CLOSE_MS;
            updatePopupPausedStyleState = -1;
            removeCallbacksFromUi(UPDATE_POPUP_REFRESH_TASK);
            detachOverlayRootView(oldRoot);
        }

        private static String shortUpdateStatus(String s) {
            if (s == null) return "";
            if (s.contains("업데이트 완료") || s.contains("적용 완료")) return " · 업데이트됨";
            if (s.contains("실패")) return " · 확인 실패";
            if (s.contains("최신")) return " · 최신";
            return "";
        }

        private static void refreshOnUiThread() {
            final Dash d = dash;
            if (!isVisible || rootOverlayView == null || d == null) return;
            removeCallbacksFromUi(REFRESH_TASK);
            long now = System.currentTimeMillis();
            if (shouldAutoClose(shownAtMs, autoClosePaused, now)) {
                hideOnUiThread();
                return;
            }

            try {
                U u = new U(sysContext);
                CarrotPacket pkt = latestSentPacket;
                NavState st = navStateRef;
                if (pkt == null && st != null) {
                    pkt = buildCarrotPacket(st);
                }
                if (pkt == null) pkt = new CarrotPacket();
                boolean statusTab = "status".equals(d.tab);

                // ---------- Shared state ----------
                String autoUpdText = lastAutoUpdateStatus;
                try {
                    File updNote = new File(installDir, "config/last_update_status.txt");
                    if (updNote.isFile()) {
                        String fromDisk = readFirstLineQuick(updNote);
                        if (fromDisk != null && !fromDisk.isEmpty()) autoUpdText = fromDisk;
                    }
                } catch (Throwable ignored) {
                }
                String versionText = "v" + BRIDGE_VERSION + shortUpdateStatus(autoUpdText);
                WlanSnapshot network = latestNetwork;
                if (!network.fresh(now)) network = collectWlanSnapshot(now);
                PanelSnapshot panel = buildPanelSnapshot(st, installDir, network, now);
                boolean txOn = panel.txOn;
                String commaIp = panel.commaIp;
                boolean commaAlive = panel.commaAlive;
                int commaTone = panel.commaTone;
                int gpsState = panel.gpsState;
                int gpsTone = panel.gpsTone;
                String ip = panel.wlanIp;
                String wlanIface = (panel.wlanIface == null || panel.wlanIface.isEmpty()) ? "wlan0" : panel.wlanIface;
                boolean usbWifi = isUsbWlanIfaceName(wlanIface);
                boolean apMode = panel.apMode;
                boolean radioOn = panel.radioOn;
                int radioTone = panel.radioTone;
                String bootMode = currentBootWirelessMode();
                int routePts = panel.routePts;
                String radioDetail = panel.radioSub;

                // Auto-detect narrow split-screen window width (< 1050dp) so rightCol hides cleanly
                int rootW = 0;
                try {
                    rootW = ((Integer) Class.forName("android.view.View").getMethod("getWidth").invoke(d.root)).intValue();
                } catch (Throwable ignored) {
                }
                boolean compactSplit = (rootW > 0 && rootW < u.dp(1050f));
                if (!d.splitCompactInit || d.splitCompactApplied != compactSplit || !statusTab) {
                    setVisible(d.rightCol, !compactSplit);
                    setVisible(d.topDots, compactSplit || !statusTab);
                    d.splitCompactApplied = compactSplit;
                    d.splitCompactInit = true;
                } else {
                    setVisible(d.topDots, false);
                }

                // ---------- Top bar ----------
                setTextIfChanged(d.versionPill, versionText);
                String shortComma = !txOn ? "꺼짐" : (commaAlive ? commaIp.replaceFirst("^\\d+\\.\\d+\\.\\d+", "") : "찾는 중");
                setTextIfChanged(d.topDotComma, "● " + shortComma);
                setTextColor(d.topDotComma, TONES[commaTone][0]);
                setTextIfChanged(d.topDotGps, "● " + formatGpsSatUsedText(st, now));
                setTextColor(d.topDotGps, TONES[gpsTone][0]);
                setTextIfChanged(d.topDotRadio, "● " + (usbWifi ? (apMode ? "USB AP" : (ip.isEmpty() ? "꺼짐" : "USB")) : (apMode ? "AP" : (ip.isEmpty() ? "꺼짐" : "WiFi"))));
                setTextColor(d.topDotRadio, TONES[radioTone][0]);

                boolean timerPaused = autoClosePaused;
                int wantedCountdownStyle = timerPaused ? 1 : 0;
                if (d.countdownStyleState != wantedCountdownStyle) {
                    if (timerPaused) {
                        u.bg(d.countdownBtn, C_PAUSE_BG, C_WARN, 1f, 8f);
                        setIconDrawable(d.countdownIcon, "play", C_WARN, 2.2f);
                        setTextColor(d.countdownText, C_WARN);
                    } else {
                        u.bg(d.countdownBtn, C_INSET, C_BORDER_STRONG, 1f, 8f);
                        setIconDrawable(d.countdownIcon, "pause", C_MUTED, 2.2f);
                        setTextColor(d.countdownText, C_TEXT_2);
                    }
                    d.countdownStyleState = wantedCountdownStyle;
                }
                setTextIfChanged(d.countdownText, formatCountdownText(shownAtMs, timerPaused, autoCloseRemainingMs, now));

                if (statusTab) {
                    // ---------- 타일 홈: Hero Speed + Road-Sign Event Spotlight ----------
                    String evKind = resolveEventKind(pkt);
                    boolean active = !"idle".equals(evKind);
                    int wantSignState = active ? 1 : 0;
                    if (d.heroSignState != wantSignState) {
                        u.bg(d.roadSign, C_WHITE, active ? C_SIGN_RED : C_SIGN_BLUE, 8f, 38f);
                        d.heroSignState = wantSignState;
                    }
                    setTextIfChanged(d.roadSign, pkt.nRoadLimitSpeed > 0 ? String.valueOf(pkt.nRoadLimitSpeed) : "--");
                    String roadTxt = (pkt.roadcate == 1 ? "고속도로" : "일반도로") + " · 순정 차속";
                    setTextIfChanged(d.roadLabel, roadTxt);
                    setTextIfChanged(d.speedText, String.valueOf(Math.round(pkt.nPosSpeed)));

                    // Simultaneous secondary event (e.g. camera primary + bump/school secondary)
                    boolean hasSecBump = active && !"bump".equals(evKind) && pkt.nSdiPlusType == 22;
                    boolean hasSecSchool = !hasSecBump && active && !"school".equals(evKind) && pkt.nSdiPlusType == 20;
                    boolean showSec = hasSecBump || hasSecSchool;
                    setVisible(d.evSecStrip, showSec);

                    // Hero tile tint/border & pill & main event zone
                    String pillKey = evKind + "#" + (pkt.uiSectionReleased ? "r" : "n") + "#" + pkt.nSdiType + "#" + (showSec ? "s" : "0");
                    if (!pillKey.equals(d.heroEventKey)) {
                        int bgCol = C_CARD, brdCol = C_BORDER, pillBg = 0xFF1E2A3B, pillFg = 0xFF7DD3FC;
                        int titleCol = C_TEXT, badgeBg = C_WARN, barFillCol = C_WARN, barTrackCol = 0xFF3A2E1B;
                        if ("fixed".equals(evKind)) {
                            bgCol = 0xFF221818; brdCol = 0xFFEF4444; pillBg = 0xFFEF4444; pillFg = 0xFFFFFFFF;
                            titleCol = 0xFFFEE2E2; badgeBg = 0xFFFCA5A5; barFillCol = 0xFFEF4444; barTrackCol = 0xFF3A2222;
                        } else if ("mobile".equals(evKind)) {
                            bgCol = 0xFF241B13; brdCol = 0xFFF97316; pillBg = 0xFFF97316; pillFg = 0xFF141517;
                            titleCol = 0xFFFFEDD5; badgeBg = 0xFFFDBA74; barFillCol = 0xFFF97316; barTrackCol = 0xFF3B2B1E;
                        } else if ("signal".equals(evKind)) {
                            bgCol = 0xFF221B13; brdCol = 0xFFF59E0B; pillBg = 0xFFF59E0B; pillFg = 0xFF141517;
                            titleCol = 0xFFFDE68A; badgeBg = 0xFFFDE68A; barFillCol = 0xFFF59E0B; barTrackCol = 0xFF3A2E1B;
                        } else if ("bump".equals(evKind) || "school".equals(evKind)) {
                            bgCol = 0xFF221D13; brdCol = C_BUMP_YELLOW_DARK; pillBg = C_BUMP_YELLOW; pillFg = 0xFF141517;
                            titleCol = 0xFFFEF08A; badgeBg = C_BUMP_YELLOW; barFillCol = C_BUMP_YELLOW; barTrackCol = 0xFF3B311B;
                        } else if ("section".equals(evKind)) {
                            bgCol = 0xFF15211D; brdCol = 0xFF34D399;
                            pillBg = pkt.uiSectionReleased ? 0xFF34D399 : 0xFF0E2F26;
                            pillFg = pkt.uiSectionReleased ? 0xFF0B1612 : 0xFFA7F3D0;
                            titleCol = 0xFFA7F3D0; badgeBg = 0xFF34D399; barFillCol = 0xFF34D399; barTrackCol = 0xFF24352F;
                        }
                        if (showSec) {
                            pillBg = 0xFFDC2626;
                            pillFg = 0xFFFFFFFF;
                        }
                        u.bg(d.heroTile, bgCol, brdCol, 2f, 22f);
                        u.bg(d.eventPill, pillBg, pillBg, 0f, 14f);
                        setTextColor(d.eventPill, pillFg);
                        setTextColor(d.evTitle, titleCol);
                        u.bg(d.evBadge, badgeBg, badgeBg, 0f, 5f);
                        u.bg(d.evBarFill, barFillCol, barFillCol, 0f, 5f);
                        try {
                            Object track = d.evBarFill.getClass().getMethod("getParent").invoke(d.evBarFill);
                            if (track != null) u.bg(track, barTrackCol, barTrackCol, 0f, 5f);
                        } catch (Throwable ignored) {
                        }
                        setSignBitmap(d.evSignImg, evKind, u.dp(92f));
                        d.heroEventKey = pillKey;
                    }

                    String pillTxt = showSec
                            ? (describeEventPill(pkt, evKind).replace(" 단속", "") + (hasSecBump ? " + 방지턱" : " + 보호구역"))
                            : describeEventPill(pkt, evKind);
                    setTextIfChanged(d.eventPill, pillTxt);
                    setVisible(d.evZoneIdle, !active);
                    setVisible(d.evZoneActive, active);

                    if (active) {
                        boolean isSection = "section".equals(evKind);
                        setVisible(d.evDistRow, !isSection);
                        setVisible(d.evSecSectionStats, isSection);
                        setVisible(d.evBadge, !isSection);
                        setVisible(d.evSecLimit, isSection);
                        if (isSection) {
                            setTextIfChanged(d.evTitle, pkt.uiSectionReleased ? "구간단속 · 탄력 해제" : "구간단속 중");
                            int effLimit = pkt.uiSectionEffectiveLimit > 0 ? pkt.uiSectionEffectiveLimit : pkt.nSdiBlockSpeed;
                            String secLimitTxt = "";
                            if (pkt.nSdiBlockSpeed > 0) {
                                secLimitTxt = (effLimit > 0 && effLimit != pkt.nSdiBlockSpeed)
                                        ? pkt.nSdiBlockSpeed + " (적용 " + effLimit + ")"
                                        : pkt.nSdiBlockSpeed + " km/h";
                            }
                            setTextIfChanged(d.evSecLimit, secLimitTxt);
                            if (pkt.nSdiBlockDist > 0) {
                                setTextIfChanged(d.evSecRemain, fmtDistNum(pkt.nSdiBlockDist));
                                setTextIfChanged(d.evSecRemainUnit, fmtDistUnit(pkt.nSdiBlockDist));
                            } else {
                                setTextIfChanged(d.evSecRemain, "-");
                                setTextIfChanged(d.evSecRemainUnit, "");
                            }
                            int avg = pkt.nSdiBlockAverageSpeed;
                            setTextIfChanged(d.evSecAvgLabel, (avg > 0 && pkt.uiSectionAvgEstimated) ? "평균 (추정)" : "평균 속도");
                            setTextIfChanged(d.evSecAvg, avg > 0 ? String.valueOf(avg) : "-");
                            setTextColor(d.evSecAvg, (avg > 0 && effLimit > 0 && avg > effLimit) ? C_WARN : C_OK);
                            setBar(d.evBarFill, d.evBarRest, (avg > 0 && effLimit > 0) ? Math.min(100, avg * 100 / Math.max(1, effLimit)) : 0);
                        } else {
                            int camType = pkt.nSdiType >= 0 ? pkt.nSdiType : pkt.nSdiPlusType;
                            int camLimit = pkt.nSdiType >= 0 ? pkt.nSdiSpeedLimit : pkt.nSdiPlusSpeedLimit;
                            int camDist = pkt.nSdiType >= 0 ? pkt.nSdiDist : pkt.nSdiPlusDist;
                            boolean isBump = "bump".equals(evKind);
                            boolean liveDist = !isBump || (st != null && st.bumpHadLiveDist);
                            setTextIfChanged(d.evTitle, describeSdiType(camType) + (camLimit > 0 ? " · " + camLimit : ""));
                            setTextIfChanged(d.evBadge, liveDist ? "실측" : "추정");
                            setTextIfChanged(d.evMainNum, camDist >= 0 ? String.valueOf(camDist) : "-");
                            setTextIfChanged(d.evMainUnit, isBump ? (liveDist ? "m 앞" : "m → 6m") : "m 앞");
                            int overKph = (camLimit > 0 && pkt.nPosSpeed > camLimit + 0.5) ? (int) Math.round(pkt.nPosSpeed - camLimit) : 0;
                            setTextIfChanged(d.evExcess, overKph > 0 ? ("초과 +" + overKph + " km/h") : "");
                            int maxRef = isBump ? Math.max(40, bumpFallbackStartDistM) : 500;
                            int barPct = camDist > 0 ? Math.max(8, Math.min(100, 100 - (camDist * 100 / maxRef))) : 100;
                            setBar(d.evBarFill, d.evBarRest, barPct);
                        }
                    }

                    if (showSec) {
                        String secKind = hasSecBump ? "bump" : "school";
                        if (!secKind.equals(d.secStripKey)) {
                            setSignBitmap(d.evSecIcon, secKind, u.dp(30f));
                            d.secStripKey = secKind;
                        }
                        int secDist = pkt.nSdiPlusDist;
                        setTextIfChanged(d.evSecText, hasSecBump ? "동시 감지 · 과속방지턱 (추정)" : "동시 감지 · 어린이보호구역");
                        setTextIfChanged(d.evSecDist, secDist > 0 ? (hasSecBump ? (secDist + "m → 6m") : (secDist + "m")) : "-");
                    }

                    // Route footer line inside Hero
                    boolean guiding = pkt.nTBTTurnType >= 0 || pkt.nGoPosDist > 0;
                    if (guiding) {
                        String turnLbl = pkt.nTBTTurnType >= 0 ? describeTurnType(pkt.nTBTTurnType) : "경로 안내 중";
                        String distStr = pkt.nTBTDist > 0 ? (" " + fmtDist(pkt.nTBTDist)) : "";
                        String cr = cleanGuideText(pkt.szTBTMainText);
                        setTextIfChanged(d.heroRouteText, "안내 중 · " + turnLbl + distStr + (cr.isEmpty() ? "" : " · " + cr));
                    } else {
                        setTextIfChanged(d.heroRouteText, "경로 안내 없음 · 단속/방지턱 5Hz 전송");
                    }
                    String codeTxt = "nSdiType=" + pkt.nSdiType + (showSec ? "+" + pkt.nSdiPlusType : "")
                            + (st != null && isSpeedBumpWarningCode(st.warningZone) ? " · wz=" + st.warningZone : "");
                    setTextIfChanged(d.heroCodeText, codeTxt);

                    // ---------- 타일 홈: Direct-Action Bento Tiles ----------
                    setTextIfChanged(d.txVal, txOn ? "ON" : "OFF");
                    setTextColor(d.txVal, txOn ? C_OK : C_MUTED);
                    setTextIfChanged(d.txSub, !txOn ? "전송 중지" : (commaAlive ? commaIp : "콤마 탐색 중"));

                    boolean secAvgOn = sectionAvgControlEnabled;
                    setTextIfChanged(d.secVal, secAvgOn ? "ON" : "OFF");
                    setTextColor(d.secVal, secAvgOn ? C_OK : C_MUTED);
                    setTextIfChanged(d.secSub, "적용율 " + commaSafetyFactorPct + "%" + (commaSafetyFactorSynced ? " 연동" : ""));

                    boolean bumpActiveNow = "bump".equals(evKind) || hasSecBump;
                    int wantBumpHl = bumpActiveNow ? 1 : 0;
                    if (d.bumpHighlightState != wantBumpHl) {
                        u.bg(d.bumpTile, bumpActiveNow ? C_BUMP_ACTIVE_BG : C_BUMP_BG,
                                bumpActiveNow ? C_BUMP_YELLOW_DARK : C_BUMP_BORDER, 1.5f, 20f);
                        setTextColor(d.bumpTileBadge, bumpActiveNow ? 0xFFFDE047 : 0xFFA79578);
                        d.bumpHighlightState = wantBumpHl;
                    }
                    setTextIfChanged(d.bumpTileBadge, bumpActiveNow ? "● 현재 적용 중" : "클수록 늦게 감속");
                    setTextIfChanged(d.bumpDistVal, bumpFallbackStartDistM + "m");
                    if (d.bumpPresetSelected != bumpFallbackStartDistM) {
                        for (int i = 0; i < BUMP_PRESETS_M.length; i++) {
                            boolean on = BUMP_PRESETS_M[i] == bumpFallbackStartDistM;
                            u.bg(d.bumpPresetBtns[i], on ? C_ACCENT : 0xFF2C261D, on ? C_ACCENT : C_BUMP_BORDER, 1f, 6f);
                            setTextColor(d.bumpPresetBtns[i], on ? C_ON_ACCENT : 0xFFC9B99F);
                        }
                        d.bumpPresetSelected = bumpFallbackStartDistM;
                    }

                    // ---------- 타일 홈: Right GPS & Wireless Summary ----------
                    int gpsFg = TONES[gpsTone][0];
                    String gKey = "g#" + gpsTone;
                    if (!gKey.equals(d.gpsToneKey)) {
                        setTextColor(d.gpsTileValue, gpsFg);
                        u.bg(d.gpsMeterFill, gpsFg, gpsFg, 0f, 3f);
                        d.gpsToneKey = gKey;
                    }
                    setTextIfChanged(d.gpsTileValue, panel.gpsValue);
                    setTextIfChanged(d.gpsTileSub, panel.gpsSub);
                    setBar(d.gpsMeterFill, d.gpsMeterRest, panel.gpsMeterPct);

                    setTextIfChanged(d.radioTileLabel, "무선 · " + wlanIface);
                    setTextIfChanged(d.radioTileValue, panel.radioValue);
                    setTextColor(d.radioTileValue, radioOn ? C_TEXT : C_FAINT);
                    setTextIfChanged(d.radioTileSub, panel.radioSub);
                } else {
                    // ---------- 무선 · 도구 ----------
                    styleSegment(u, d.segAp, "ap".equals(bootMode));
                    styleSegment(u, d.segWifi, "wifi".equals(bootMode));
                    styleSegment(u, d.segOff, "off".equals(bootMode));
                    String desc;
                    if ("ap".equals(bootMode)) {
                        desc = "부팅할 때 핫스팟을 켜고 유지합니다. (WiFi와 동시 사용 불가)";
                    } else if ("wifi".equals(bootMode)) {
                        desc = "부팅할 때 WiFi에 연결합니다. (무선 CarPlay/AA 사용 불가)";
                    } else {
                        desc = "부팅할 때 핫스팟과 WiFi를 자동으로 켜지 않습니다.";
                    }
                    setTextIfChanged(d.modeDesc, desc);
                    setTextIfChanged(d.updateHint, versionText);

                    setTextIfChanged(d.diagIp, ip.isEmpty() ? "연결 없음" : ip + " (" + wlanIface + (apMode ? " · AP)" : " · WiFi)"));
                    setTextIfChanged(d.diagComma, !txOn ? "전송 꺼짐" : (commaAlive ? commaIp + " · 적용율 " + commaSafetyFactorPct + "%" : "찾는 중"));
                    setTextColor(d.diagComma, commaAlive ? C_TEXT : C_WARN);
                    String targets = latestTargetsStr == null ? "" : latestTargetsStr.replace("[", "").replace("]", "");
                    setTextIfChanged(d.diagTargets, targets.isEmpty() ? "-" : targets);
                    setTextIfChanged(d.diagRoute, routePts > 0 ? routePts + "pt · OSRM" : "대기");
                    String gdKey = "gd#" + gpsTone;
                    if (!gdKey.equals(d.gpsDiagKey)) {
                        setTextColor(d.diagGpsStatus, TONES[gpsTone][0]);
                        d.gpsDiagKey = gdKey;
                    }
                    setTextIfChanged(d.diagGpsStatus, formatGpsDiagStatus(st, now));
                    setTextIfChanged(d.diagGpsPos, formatGpsPosition(st, now));
                    String radioPrefix = usbWifi
                            ? (apMode ? "USB 핫스팟(AP) · " : (ip.isEmpty() ? "" : "USB WiFi(Client) · "))
                            : (apMode ? "핫스팟(AP) · " : (ip.isEmpty() ? "" : "WiFi(Client) · "));
                    setTextIfChanged(d.diagRadio, radioPrefix + radioDetail);
                    setTextIfChanged(d.diagBridge, txOn ? ("UDP 7706 · 5Hz · #" + pkt.carrotIndex) : "전송 일시정지");
                    updateSystemResourceBadge(now);
                    setTextIfChanged(d.diagCpu, cachedCpuText);
                    setTextIfChanged(d.diagRam, cachedRamText);
                    setTextIfChanged(d.diagBump, bumpFallbackStartDistM + "m (20~150m)");
                }

                // ---------- Top-bar status message ----------
                String msg = stripLeadingSymbols(actionBannerMsg);
                if (msg.isEmpty()) msg = statusTab ? "MAP 3회 · 열기/닫기" : "설정은 바로 저장됩니다";
                setTextIfChanged(d.messageText, msg);
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                System.out.println("[CarrotBridge] Dashboard refresh error: " + cause);
            }

            postDelayedToUi(REFRESH_TASK, 500L);
        }

        private static boolean isBootAutoHotspotEnabled(String dir) {
            try {
                File conf = new File(dir, "config/hotspot_auto.conf");
                if (conf.isFile()) {
                    String val = readFirstLineQuick(conf);
                    if ("0".equals(val)) return false;
                    if ("1".equals(val)) return true;
                }
            } catch (Throwable ignored) {
            }
            String autoProp = getSystemProperty("persist.sys.hotspot.auto", "1");
            return !"0".equals(autoProp);
        }

        private static boolean isBootAutoWifiEnabled(String dir) {
            try {
                File conf = new File(dir, "config/wifi_auto.conf");
                if (conf.isFile()) {
                    return "1".equals(readFirstLineQuick(conf));
                }
            } catch (Throwable ignored) {
            }
            return false; // default OFF (auto-hotspot is the default boot mode)
        }

        /**
         * Boot wireless mode: "ap" (auto-hotspot) | "wifi" (auto-WiFi(Client)) | "off" (manual).
         * The Broadcom firmware runs either softap OR sta (tcc.wifi.firmware.mode), so the modes are exclusive:
         * - ap   : hotspot_auto=1, wifi_auto=0, switch the radio to AP now (STA off first).
         * - wifi : hotspot_auto=0, wifi_auto=1, switch the radio to STA now (AP off first).
         * - off  : both 0; the current radio state is left as is, nothing is enabled on the next boot.
         * bridge-daemon.sh reads both files at boot and in its 5 s loop.
         */
        private static void setBootWirelessModeFromUi(final String mode) {
            final boolean ap = "ap".equals(mode);
            final boolean wifi = "wifi".equals(mode);
            if (mode.equals(currentBootWirelessMode())) {
                postToUi(REFRESH_TASK);
                return;
            }
            try {
                writeBytesAtomic(new File(installDir, "config/hotspot_auto.conf"), (ap ? "1\n" : "0\n").getBytes(UTF8));
                writeBytesAtomic(new File(installDir, "config/wifi_auto.conf"), (wifi ? "1\n" : "0\n").getBytes(UTF8));
                if (ap) new File(HOTSPOT_PAUSE_FILE).delete();
            } catch (Throwable ignored) {
            }
            if (ap) {
                actionBannerMsg = "부팅 시 무선 모드: 핫스팟(AP) — WiFi(Client)를 끄고 핫스팟을 켭니다";
            } else if (wifi) {
                actionBannerMsg = "부팅 시 무선 모드: WiFi(Client) — 핫스팟을 끄고 WiFi를 켭니다 (무선 CarPlay/AA 사용 불가)";
            } else {
                actionBannerMsg = "부팅 시 무선 모드: 끄기(수동) — 부팅 때 핫스팟·WiFi를 자동으로 켜지 않습니다";
            }
            postToUi(REFRESH_TASK);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (ap) {
                            execCommandCapture(new String[]{"/system/bin/setprop", "persist.sys.hotspot.auto", "1"}, 10);
                            execCommandCapture(new String[]{"/system/bin/setprop", "wifi.hotspot.subscription", "true"}, 10);
                            execCommandCapture(new String[]{"/system/bin/setprop", "wifi.hotspot.apn", "Public"}, 10);
                            // setWifiEnabled(false) first: setWifiApEnabled fails while STA is up (same as bridge-daemon.sh enable_hotspot)
                            execCommandCapture(new String[]{"/system/bin/service", "call", "wifi", "13", "i32", "0"}, 10);
                            try { Thread.sleep(1000L); } catch (InterruptedException ignored) {}
                            execCommandCapture(new String[]{"/system/bin/service", "call", "wifi", "29", "i32", "0", "i32", "1"}, 10);
                        } else {
                            execCommandCapture(new String[]{"/system/bin/setprop", "persist.sys.hotspot.auto", "0"}, 10);
                            execCommandCapture(new String[]{"/system/bin/setprop", "wifi.hotspot.subscription", "false"}, 10);
                            if (wifi) {
                                // setWifiApEnabled(null, false) -> setWifiEnabled(true)
                                execCommandCapture(new String[]{"/system/bin/service", "call", "wifi", "29", "i32", "0", "i32", "0"}, 10);
                                try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
                                execCommandCapture(new String[]{"/system/bin/service", "call", "wifi", "13", "i32", "1"}, 10);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    notifyPanelWidget(buildPanelSnapshot(navStateRef, installDir, latestNetwork.peers.size(), System.currentTimeMillis()));
                    postToUi(REFRESH_TASK);
                }
            }, "SetBootWirelessMode").start();
        }

        private static void toggleCommaTxFromUi() {
            final boolean nextState = !commaTxEnabled;
            commaTxEnabled = nextState;
            if (!nextState) {
                discoveredCarrotIp = "";
                discoveredCarrotTimeMs = 0L;
                latestTargetsStr = "[전송 중지됨 (OFF)]";
            }
            try {
                File conf = new File(installDir, "config/comma_tx_enabled.conf");
                writeBytesAtomic(conf, (nextState ? "1\n" : "0\n").getBytes(UTF8));
            } catch (Throwable ignored) {
            }
            actionBannerMsg = nextState
                    ? "콤마 데이터 전송을 다시 켰습니다"
                    : "콤마 데이터 전송을 껐습니다";
            notifyPanelWidget(buildPanelSnapshot(navStateRef, installDir, latestNetwork.peers.size(), System.currentTimeMillis()));
            postToUi(REFRESH_TASK);
        }

        private static void toggleSectionAvgControlFromUi() {
            final boolean nextState = !sectionAvgControlEnabled;
            sectionAvgControlEnabled = nextState;
            try {
                File conf = new File(installDir, "config/section_avg_control.conf");
                writeBytesAtomic(conf, (nextState ? "1\n" : "0\n").getBytes(UTF8));
            } catch (Throwable ignored) {
            }
            actionBannerMsg = nextState
                    ? "구간단속 평균속도 탄력제어를 켰습니다"
                    : "구간단속 평균속도 탄력제어를 껐습니다";
            postToUi(REFRESH_TASK);
        }

        private static void setBumpFallbackDistFromUi(int targetM) {
            int next = clampBumpFallbackStartDistM(targetM);
            bumpFallbackStartDistM = next;
            saveBumpFallbackDistConfig(installDir, next);
            actionBannerMsg = "방지턱 감지 시 예상 거리: " + next + "m (클수록 감속 늦게 시작)";
            postToUi(REFRESH_TASK);
        }

        private static void adjustBumpFallbackDistFromUi(int deltaM) {
            int cur = bumpFallbackStartDistM;
            int next = clampBumpFallbackStartDistM(cur + deltaM);
            if (next == cur) {
                actionBannerMsg = "방지턱 감지 시 예상 거리 범위: " + BUMP_FALLBACK_MIN_DIST_M + "m ~ " + BUMP_FALLBACK_MAX_DIST_M + "m";
                postToUi(REFRESH_TASK);
                return;
            }
            setBumpFallbackDistFromUi(next);
        }

        private static String updateSystemResourceBadge(long nowMs) {
            if (nowMs - lastSysBadgeMs < 950L && cachedSysBadgeText != null) {
                return cachedSysBadgeText;
            }
            lastSysBadgeMs = nowMs;
            try {
                int cpuPct = sampleCpuUsagePercent();
                Double tempC = readCpuTemperatureCelsius();
                String cpuPart;
                if (tempC != null) {
                    cpuPart = String.format(Locale.US, "CPU %.0f°C · %d%%", tempC, cpuPct);
                } else {
                    int freqMhz = readCpuFreqMhz();
                    cpuPart = freqMhz > 0
                            ? ("CPU " + cpuPct + "% · " + freqMhz + "MHz")
                            : ("CPU " + cpuPct + "%");
                }
                String ramPart = readRamUsageSummary();
                cachedSysBadgeText = cpuPart + "    " + ramPart;
                cachedCpuText = cpuPart.startsWith("CPU ") ? cpuPart.substring(4) : cpuPart;
                cachedRamText = ramPart.startsWith("RAM ") ? ramPart.substring(4) : ramPart;
            } catch (Throwable ignored) {
            }
            return cachedSysBadgeText;
        }

        private static Double readCpuTemperatureCelsius() {
            try {
                if (!thermalSearchDone) {
                    thermalSearchDone = true;
                    String[] candidates = new String[]{
                            "/sys/class/thermal/thermal_zone0/temp",
                            "/sys/class/thermal/thermal_zone1/temp",
                            "/sys/devices/virtual/thermal/thermal_zone0/temp",
                            "/sys/class/hwmon/hwmon0/temp1_input",
                            "/sys/class/hwmon/hwmon0/device/temp1_input",
                            "/sys/class/hwmon/hwmon1/temp1_input",
                            "/sys/devices/platform/tcc-tsensor/temp",
                            "/sys/bus/platform/devices/tcc-tsensor/temp",
                            "/proc/tcc_tsensor"
                    };
                    for (String p : candidates) {
                        File f = new File(p);
                        if (f.isFile() && f.canRead()) {
                            cachedThermalFile = f;
                            break;
                        }
                    }
                    if (cachedThermalFile == null) {
                        String[] dirs = new String[]{"/sys/class/thermal", "/sys/class/hwmon"};
                        for (String d : dirs) {
                            File dir = new File(d);
                            File[] children = dir.listFiles();
                            if (children == null) continue;
                            for (File sub : children) {
                                for (String leaf : new String[]{"temp", "temp1_input", "device/temp1_input"}) {
                                    File cand = new File(sub, leaf);
                                    if (cand.isFile() && cand.canRead()) {
                                        cachedThermalFile = cand;
                                        break;
                                    }
                                }
                                if (cachedThermalFile != null) break;
                            }
                            if (cachedThermalFile != null) break;
                        }
                    }
                }
                if (cachedThermalFile != null) {
                    String raw = readFirstLineQuick(cachedThermalFile);
                    double v = parseLeadingDouble(raw, -999.0);
                    if (v > -900.0) {
                        if (v >= 1000.0) v = v / 1000.0;
                        else if (v >= 150.0) v = v / 10.0;
                        if (v >= -30.0 && v <= 135.0) {
                            return Double.valueOf(v);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private static int readCpuFreqMhz() {
            try {
                File f = new File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq");
                if (f.isFile() && f.canRead()) {
                    int khz = parseIntSafe(readFirstLineQuick(f), 0);
                    if (khz > 1000) return khz / 1000;
                }
            } catch (Throwable ignored) {
            }
            return 0;
        }

        private static int sampleCpuUsagePercent() {
            try {
                String line = readFirstLineQuick(new File("/proc/stat"));
                if (line != null && line.startsWith("cpu")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 5) {
                        long user = Long.parseLong(parts[1]);
                        long nice = Long.parseLong(parts[2]);
                        long sys = Long.parseLong(parts[3]);
                        long idle = Long.parseLong(parts[4]);
                        long iowait = parts.length >= 6 ? Long.parseLong(parts[5]) : 0L;
                        long irq = parts.length >= 7 ? Long.parseLong(parts[6]) : 0L;
                        long softirq = parts.length >= 8 ? Long.parseLong(parts[7]) : 0L;
                        long idleAll = idle + iowait;
                        long total = user + nice + sys + idleAll + irq + softirq;
                        long dTotal = total - lastCpuTotalTicks;
                        long dIdle = idleAll - lastCpuIdleTicks;
                        lastCpuTotalTicks = total;
                        lastCpuIdleTicks = idleAll;
                        if (dTotal > 0L) {
                            int pct = (int) Math.round(((dTotal - dIdle) * 100.0) / dTotal);
                            lastCpuLoadPct = Math.max(0, Math.min(100, pct));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return lastCpuLoadPct;
        }

        private static String readRamUsageSummary() {
            BufferedReader br = null;
            try {
                File memFile = new File("/proc/meminfo");
                if (!memFile.exists()) return "RAM --";
                br = new BufferedReader(new InputStreamReader(new FileInputStream(memFile), UTF8));
                long totalKb = 0L;
                long freeKb = 0L;
                long buffersKb = 0L;
                long cachedKb = 0L;
                String line;
                int found = 0;
                while ((line = br.readLine()) != null && found < 4) {
                    if (line.startsWith("MemTotal:")) {
                        totalKb = (long) parseLeadingDouble(line.substring(9), 0.0);
                        found++;
                    } else if (line.startsWith("MemFree:")) {
                        freeKb = (long) parseLeadingDouble(line.substring(8), 0.0);
                        found++;
                    } else if (line.startsWith("Buffers:")) {
                        buffersKb = (long) parseLeadingDouble(line.substring(8), 0.0);
                        found++;
                    } else if (line.startsWith("Cached:")) {
                        cachedKb = (long) parseLeadingDouble(line.substring(7), 0.0);
                        found++;
                    }
                }
                if (totalKb > 0L) {
                    long usedKb = Math.max(0L, totalKb - freeKb - buffersKb - cachedKb);
                    long totalMb = totalKb / 1024L;
                    long usedMb = usedKb / 1024L;
                    return "RAM " + usedMb + " / " + totalMb + "MB";
                }
            } catch (Throwable ignored) {
            } finally {
                if (br != null) try { br.close(); } catch (Exception ignored) {}
            }
            return "RAM --";
        }

        private static String readFirstLineQuick(File f) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF8));
                String s = br.readLine();
                return s != null ? s.trim() : "";
            } catch (Throwable e) {
                return "";
            } finally {
                if (br != null) try { br.close(); } catch (Exception ignored) {}
            }
        }

        private static void triggerManualUpdateFromUi() {
            actionBannerMsg = "⏳ GitHub 최신 버전(GRT47/HKG_5W_CarrotNavi) 확인 중...";
            postToUi(REFRESH_TASK);
            triggerBackgroundAutoUpdate(installDir, 0L, true);
        }

        public static void notifyUpdateResult(int rc, String nowStr) {
            if (rc == 0) {
                actionBannerMsg = "✅ 현재 최신 버전(v" + BRIDGE_VERSION + ")입니다. (" + nowStr + ")";
            } else if (rc == 10) {
                actionBannerMsg = "🎉 업데이트 적용 완료! 브릿지 데몬을 재시작합니다...";
            } else if (rc == 11) {
                actionBannerMsg = "🎉 분할화면 패널 자동 설치 완료! (순정 분할화면 설정에서 CarrotNavi 체크) (" + nowStr + ")";
            } else {
                actionBannerMsg = "⚠️ GitHub 연결 실패 (LTE/데이터 연결 상태를 확인해주세요)";
            }
            postToUi(REFRESH_TASK);
        }

        private static void triggerManualDumpFromUi() {
            actionBannerMsg = "⏳ USB 및 로컬 경로로 TBT 정밀 덤프 저장 중...";
            postToUi(REFRESH_TASK);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        File script = new File(installDir, "scripts/tbt-dump.sh");
                        if (script.exists()) {
                            // The dump script already sends Eng.LogSetting before capture.
                            execCommandCapture(new String[]{"/system/bin/sh", script.getAbsolutePath()}, 200);
                        } else {
                            enableMnsoftClusterLogging();
                        }
                        String nowStr = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                        File usbDir = new File("/storage/usb0/HKG_TBT_Dump");
                        if (usbDir.exists()) {
                            actionBannerMsg = "✅ USB(/storage/usb0/HKG_TBT_Dump) 및 로컬 덤프 저장 완료! (" + nowStr + ")";
                        } else {
                            actionBannerMsg = "✅ 로컬(" + DUMP_DIR_PATH + ") 덤프 완료! (USB 꽂으면 자동 복사됨)";
                        }
                    } catch (Throwable t) {
                        actionBannerMsg = "⚠️ 덤프 실행 중 오류: " + t.getMessage();
                    }
                    postToUi(REFRESH_TASK);
                }
            }, "ManualDumpTrigger").start();
        }

        private static void openHotspotSettingsFromUi() {
            actionBannerMsg = "⏳ 순정 Wi-Fi 핫스팟 설정 화면을 여는 중...";
            hideOnUiThread();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        execCommandCapture(new String[]{"/system/bin/setprop", "wifi.hotspot.subscription", "true"}, 10);
                        execCommandCapture(new String[]{"/system/bin/setprop", "wifi.hotspot.apn", "Public"}, 10);
                        String out = execCommandCapture(new String[]{
                                "/system/bin/am", "start",
                                "-a", "android.intent.action.MAIN",
                                "-c", "android.intent.category.LAUNCHER",
                                "-f", "0x10010000",
                                "-n", "com.hkmc.wifisettings/com.hkmc.wifisettings.WifiHotspot"
                        }, 20);
                        if (out.contains("Error") || out.contains("Exception") || out.contains("does not exist")) {
                            execCommandCapture(new String[]{
                                    "/system/bin/am", "start",
                                    "-f", "0x10000000",
                                    "-n", "com.hkmc.system.app.engineering/.module.WifiInfo"
                            }, 20);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "HotspotSettingsLauncher").start();
        }

        private static void openEngineeringWifiFromUi() {
            actionBannerMsg = "⏳ 엔지니어링 WiFi 설정 화면을 여는 중...";
            hideOnUiThread();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        execCommandCapture(new String[]{
                                "/system/bin/am", "start",
                                "-f", "0x10000000",
                                "-n", "com.hkmc.system.app.engineering/.module.WifiInfo"
                        }, 20);
                    } catch (Throwable ignored) {
                    }
                }
            }, "EngineeringWifiLauncher").start();
        }

        private static void openWifiClientSettingsFromUi() {
            actionBannerMsg = "⏳ 순정 WiFi(Client) 설정 화면을 여는 중...";
            // While auto-hotspot is ON, bridge-daemon.sh re-enables the AP every 5 s, which would kill any WiFi(Client)
            // connection made here. Pause that maintenance until the next boot (the daemon deletes this file at startup).
            try {
                ensureRamTmpDir();
                writeBytesNoSync(new File(HOTSPOT_PAUSE_FILE), "1\n".getBytes(UTF8));
            } catch (Throwable ignored) {
            }
            hideOnUiThread();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String out = execCommandCapture(new String[]{
                                "/system/bin/am", "start",
                                "-a", "android.intent.action.MAIN",
                                "-f", "0x10010000",
                                "-n", "com.hkmc.wifisettings/com.hkmc.wifisettings.WifiClientSettings"
                        }, 20);
                        if (out.contains("Error") || out.contains("Exception") || out.contains("does not exist")) {
                            execCommandCapture(new String[]{
                                    "/system/bin/am", "start",
                                    "-f", "0x10000000",
                                    "-n", "com.hkmc.system.app.engineering/.module.WifiInfo"
                            }, 20);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "WifiClientSettingsLauncher").start();
        }

        private static void disableViewEffects(Object view, boolean hideAccessibility) {
            try {
                Class<?> viewCls = Class.forName("android.view.View");
                viewCls.getMethod("setSoundEffectsEnabled", boolean.class).invoke(view, false);
                viewCls.getMethod("setHapticFeedbackEnabled", boolean.class).invoke(view, false);
                if (hideAccessibility) {
                    // 4 = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    viewCls.getMethod("setImportantForAccessibility", int.class).invoke(view, 4);
                }
            } catch (Throwable ignored) {
            }
        }

        private static void setTextViewStyle(Object tv, String text, float sizeSp, int color, boolean bold) throws Exception {
            Class<?> tvCls = Class.forName("android.widget.TextView");
            tvCls.getMethod("setText", CharSequence.class).invoke(tv, text);
            tvCls.getMethod("setTextSize", int.class, float.class).invoke(tv, 2, sizeSp); // 2 = COMPLEX_UNIT_SP
            tvCls.getMethod("setTextColor", int.class).invoke(tv, color);
            if (bold) {
                Class<?> tfCls = Class.forName("android.graphics.Typeface");
                Object defaultBold = tfCls.getField("DEFAULT_BOLD").get(null);
                tvCls.getMethod("setTypeface", tfCls, int.class).invoke(tv, defaultBold, 1);
            }
        }

        private static void setRoundedBg(Object view, int fillColor, int strokeColor, int strokeWidthPx, float radiusPx) throws Exception {
            Class<?> gdCls = Class.forName("android.graphics.drawable.GradientDrawable");
            Class<?> drawableCls = Class.forName("android.graphics.drawable.Drawable");
            Class<?> viewCls = Class.forName("android.view.View");
            Object gd = gdCls.getConstructor().newInstance();
            gdCls.getMethod("setColor", int.class).invoke(gd, fillColor);
            gdCls.getMethod("setCornerRadius", float.class).invoke(gd, radiusPx);
            gdCls.getMethod("setStroke", int.class, int.class).invoke(gd, strokeWidthPx, strokeColor);
            viewCls.getMethod("setBackgroundDrawable", drawableCls).invoke(view, gd);
        }

        private static void setMargins(Object marginLp, int l, int t, int r, int b) throws Exception {
            Class<?> mlpCls = Class.forName("android.view.ViewGroup$MarginLayoutParams");
            mlpCls.getMethod("setMargins", int.class, int.class, int.class, int.class).invoke(marginLp, l, t, r, b);
        }

        /**
         * Uses View.OnTouchListener returning Boolean.TRUE so View.dispatchTouchEvent() returns immediately
         * without ever entering View.onTouchEvent() -> View.performClick() -> View.playSoundEffect(0) ->
         * AudioManager.querySoundEffectsEnabled() -> Settings.System.getInt() -> ActivityManagerService.getContentProvider("settings"),
         * which throws SecurityException("Unable to find app for caller ...") in a standalone app_process.
         */
        private static void attachClickListener(Object view, final Runnable action) throws Exception {
            installTouchOnUpListener(view, true, action);
        }

        private static void attachClickListener(Object view, final boolean resetTimer, final Runnable action) throws Exception {
            installTouchOnUpListener(view, resetTimer, action);
        }

        private static void attachPopupClickListener(Object view, final Runnable action) throws Exception {
            installTouchOnUpListener(view, false, action);
        }

        private static void attachTouchSwallowListener(Object view) throws Exception {
            installTouchOnUpListener(view, false, null);
        }

        private static void installTouchOnUpListener(Object view, final boolean resetTimer, final Runnable action) throws Exception {
            disableViewEffects(view, false);
            Class<?> touchListenerCls = Class.forName("android.view.View$OnTouchListener");
            Class<?> viewCls = Class.forName("android.view.View");
            viewCls.getMethod("setClickable", boolean.class).invoke(view, true);
            Object proxy = Proxy.newProxyInstance(
                    touchListenerCls.getClassLoader(),
                    new Class<?>[]{touchListenerCls},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxyObj, Method method, Object[] args) {
                            String mName = method.getName();
                            if ("equals".equals(mName)) {
                                return Boolean.valueOf(args != null && args.length == 1 && proxyObj == args[0]);
                            }
                            if ("hashCode".equals(mName)) {
                                return Integer.valueOf(System.identityHashCode(proxyObj));
                            }
                            if ("toString".equals(mName)) {
                                return "CarrotTouchListener";
                            }
                            if ("onTouch".equals(mName) && action != null && args != null && args.length >= 2 && args[1] != null) {
                                try {
                                    Object motionEvent = args[1];
                                    int act = ((Integer) motionEvent.getClass().getMethod("getAction").invoke(motionEvent)).intValue() & 0xFF;
                                    if (act == 1) { // MotionEvent.ACTION_UP = 1
                                        if (resetTimer && !autoClosePaused) {
                                            shownAtMs = System.currentTimeMillis();
                                        }
                                        action.run();
                                    }
                                } catch (Throwable t) {
                                    System.out.println("[CarrotBridge] Button touch error: " + t);
                                }
                                return Boolean.TRUE;
                            }
                            return Boolean.TRUE;
                        }
                    }
            );
            viewCls.getMethod("setOnTouchListener", touchListenerCls).invoke(view, proxy);
        }
    }

    private static String getSystemProperty(String key, String def) {
        try {
            Class<?> spCls = Class.forName("android.os.SystemProperties");
            String val = (String) spCls.getMethod("get", String.class, String.class).invoke(null, key, def);
            return (val == null || val.isEmpty()) ? def : val;
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static String describeSdiType(int sdiType) {
        switch (sdiType) {
            case -1: return "없음";
            case 0: return "신호+과속 카메라(0)";
            case 1: return "고정식 과속카메라(1)";
            case 2: return "가변형 단속카메라(2)";
            case 3: return "신호+과속 카메라(3)";
            case 4: return "구간단속 카메라(4)";
            case 7: return "이동식 단속카메라(7)";
            case 8: return "고정식(박스) 카메라(8)";
            case 9: return "버스전용차로 단속(9)";
            case 15: return "혼잡통행료/톨게이트(15)";
            case 20: return "어린이보호구역/스쿨존(20)";
            case 21: return "급커브 주의구간(21)";
            case 22: return "과속방지턱(22)";
            case 66: return "합류도로 주의(66)";
            case 75: return "후면 과속카메라(75)";
            case 76: return "후면 신호+과속카메라(76)";
            default: return "기타안전구간(" + sdiType + ")";
        }
    }

    public static String describeTurnType(int turnType) {
        switch (turnType) {
            case -1:
            case 0: return "안내없음";
            case 6: return "우측 차로 분기";
            case 7: return "좌측 차로 분기";
            case 11: return "직진";
            case 12: return "좌회전";
            case 13: return "우회전";
            case 14: return "유턴(U-Turn)";
            case 16: return "8시방향 급좌회전";
            case 17: return "좌측 분기";
            case 18: return "2시방향 우측방면";
            case 19: return "4시방향 급우회전";
            case 43: return "우측 고가/지하차도 진입";
            case 44: return "좌측 고가/지하차도 진입";
            case 51: return "직진/도로안내";
            case 75: return "고속도로 첫 출구";
            case 101: return "우측 출구(IC/JC)";
            case 102: return "좌측 출구(IC/JC)";
            case 104: return "고속도로 분기(우)";
            case 105: return "고속도로 분기(좌)";
            case 131: return "회전교차로(로터리)";
            case 153: return "톨게이트";
            case 201: return "목적지 도착";
            default: return "회전(" + turnType + ")";
        }
    }

    // =========================================================================
    // SELF-TEST SUITE (Runs on Host JVM or Target Android)
    // =========================================================================

    private static void testServiceDumps(String clusterText, String locationText) throws Exception {
        class TestReader extends ServiceDumpReader {
            int binderCalls;
            int commandCalls;
            String reply;

            TestReader(String name, String text) {
                super(name, 150);
                reply = text;
            }

            @Override String readBinder() throws Exception {
                binderCalls++;
                if (reply == null) throw new IOException("service unavailable");
                return reply;
            }

            @Override String readCommand() {
                return "fallback-" + (++commandCalls);
            }
        }

        TestReader cluster = new TestReader(ServiceDumpReader.CLUSTER, clusterText);
        TestReader location = new TestReader(ServiceDumpReader.LOCATION, locationText);
        for (int i = 0; i < 120; i++) {
            if (!clusterText.equals(cluster.read(i * 500L))) throw new AssertionError("Binder dump mismatch");
        }
        if (cluster.binderCalls != 120 || cluster.commandCalls != 0) {
            throw new AssertionError("Must read a fresh snapshot every poll without spawning dumpsys");
        }
        cluster.reply = "TBT Info:\n";
        if (!"fallback-1".equals(cluster.read(60000L)) || !"fallback-2".equals(cluster.read(60500L))
                || cluster.binderCalls != 121 || !locationText.equals(location.read(60500L))) {
            throw new AssertionError("Incomplete dump must fall back immediately, independently per service");
        }
        cluster.reply = clusterText;
        location.reply = null;
        if (!"fallback-1".equals(location.read(61000L)) || !clusterText.equals(cluster.read(120000L))
                || cluster.commandCalls != 2 || cluster.binderCalls != 122) {
            throw new AssertionError("Service dump exception or automatic Binder recovery failed");
        }
        if (!"a\nb\n".equals(readLines(new java.io.ByteArrayInputStream("a\r\nb\nc\n".getBytes(UTF8)), 2))) {
            throw new AssertionError("Service dump line limit mismatch");
        }
    }

    public static int runSelfTest() throws Exception {
        NavState st = new NavState();

        // 1. Test School Zone + Fixed Camera + Section Control + TBT Right Turn
        parseLogcatLine("D/ BrdCast( 1168): action:Intent { act=com.mnsoft.navi.GuidStatus flg=0x10 } [BrdCast]Bundle[{bGuid=true}]", st, null);
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateTBTTrapInfo() fixedSpeed: 60 mobileSpeed: 0 overSpeedAlarm: 1 redlineSpeed: 0 nonSpeed: 0 warningZone: 2 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 62 speedLimit: 60 busSpeed: 0 speedLimitType: 1 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", st, null);
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateNaviWarnDist() overDec: 320 underDec: 0 scale: 0", st, null);
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 1 setDestStatus: 1 offRouteStatus: 0 nextTurnType1: 13 naviValidity: 1 nextTurnDist1: 250 curLinkCntLane: 6 curRoadClass: 4 nextTurnType2: 18 nextTurnDist2: 120 rangeCamInfo: 0 rangeCamDist: 0 rangeCamSpdLimit: 0 rangeCamAvgMovingSpd: 0", st, null);
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateTBTSubInfo2C() distToPoint1_unit: 0 distToPoint1_F: 0 distToPoint1_I: 120 distToPoint2_unit: 15 distToPoint2_F: 0 distToPoint2_I: 0", st, null);

        // Simulate com.mnsoft.navi's byte-swapped UTF-16LE string for "강남역사거리"
        String origCross = "강남역사거리";
        String mnsoftSwapped = new String(origCross.getBytes(UTF16), UTF16LE);
        parseLogcatLine("D/ClusterService(  612): updateTPCrossroadName()::crossroadname is " + mnsoftSwapped, st, null);

        String sampleDump = "Navigation Cluster:\n"
                + "  TBT Info:\n"
                + "    Display Type  = TURN\n"
                + "    Direction     = 90.0\n"
                + "    Distance      = 250.0 METER\n"
                + "    BarGraph Level= 65\n"
                + "  TBT SubInfo:\n"
                + "    distance      = 12.4 KILO-METER | minutes = 24\n";
        parseDumpsysCluster(sampleDump, st);

        CarrotPacket pkt = buildCarrotPacket(st);
        if (pkt.nSdiType != 1 || pkt.nSdiSpeedLimit != 60 || pkt.nSdiDist != 320) {
            throw new AssertionError("Fixed camera SDI mismatch: " + pkt.toJson());
        }
        if (pkt.nSdiPlusType != 20 || pkt.nSdiPlusSpeedLimit != 30) {
            throw new AssertionError("School zone secondary SDI mismatch: " + pkt.toJson());
        }
        if (pkt.nTBTTurnType != 13 || pkt.nTBTDist != 250 || !origCross.equals(pkt.szTBTMainText)) {
            throw new AssertionError("TBT 1st turn mismatch: " + pkt.toJson());
        }
        if (pkt.nTBTTurnTypeNext != 102 || pkt.nTBTDistNext != 120) {
            throw new AssertionError("TBT 2nd turn mismatch: " + pkt.toJson());
        }
        if (pkt.nGoPosDist != 12400 || pkt.nGoPosTime != 1440) {
            throw new AssertionError("Destination remain mismatch: " + pkt.toJson());
        }

        // 1b. Test all-1s bitfield invalid sentinels in updateSCC_HU_Navi_P and hex DisplayType=0xd + UTF-16LI crossroad name
        NavState stReal = new NavState();
        parseLogcatLine("D/ClusterService(  594): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 2 setDestStatus: 1 offRouteStatus: 0 nextTurnType1: 12 naviValidity: 0 nextTurnDist1: 120 curLinkCntLane: 4 curRoadClass: 4 nextCamType: 15 nextCamDist: 1023 nextCamSpdLimit: 15 rangeCamInfo: 7 rangeCamDist: 65535 rangeCamSpdLimit: 15 rangeCamAvgMovingSpd: 0", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] DisplayType = 0xd", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 270.0", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] sendCluster_H_U_Navi_T_TurnName() UTF-16LI = 평촌지북로", stReal, null);
        parseLogcatLine("D/NavigationCluster( 1235): updateTBTSubInfo() distance: 2.7 unit: 1 arrivalTimeType: 2 hour: 5 min: 45", stReal, null);
        parseLogcatLine("D/ClusterService(  594): NaviCluster.updateRemainDis() remained_distance: 110 under_decimal: 0 scale_unit: 0 bar_graph_level: 85", stReal, null);
        CarrotPacket realPkt = buildCarrotPacket(stReal);
        if (realPkt.nSdiType != -1 || realPkt.nSdiSpeedLimit != 0) {
            throw new AssertionError("All-1s SCC sentinel should not produce phantom camera: " + realPkt.toJson());
        }
        if (realPkt.nTBTTurnType != 12 || realPkt.nTBTDist != 110 || !"평촌지북로".equals(realPkt.szTBTMainText) || realPkt.nGoPosDist != 2700) {
            throw new AssertionError("Real-vehicle TBT hex DisplayType/UTF-16LI/remainDis mismatch: " + realPkt.toJson());
        }

        // 1c. Test Gen5W real-vehicle speed camera encoding (fixedSpeed=0, speedInfoType=1/5, cameraSafetyAlert1/3, 4-line updateNaviWarnDist)
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 0 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 50 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", stReal, null);
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateNaviWarnDist() warnDistOverDec: 290 warnDistUnderDec: 0 warnDistScale: 0", stReal, null);
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateNaviWarnDist() unit1: 15 unit2: 15 unit3: 15", stReal, null);
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateNaviWarnDist() popupInfo: 0 popupDistOverDec: 65535 popupDistUnderDec: 15", stReal, null);
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateNaviWarnDist() popupDistScale: 15", stReal, null);
        // Subsequent updateTBTTrapInfo must not wipe camWarnDistM while speedInfoType/cameraSafetyAlert is active
        parseLogcatLine("D/ClusterService(  554): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 0 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 50 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", stReal, null);
        CarrotPacket cam1Pkt = buildCarrotPacket(stReal);
        if (cam1Pkt.nSdiType != 1 || cam1Pkt.nSdiSpeedLimit != 50 || cam1Pkt.nSdiDist != 290) {
            throw new AssertionError("Gen5W 50km/h fixed camera mismatch: " + cam1Pkt.toJson());
        }

        // Gen5W 70km/h Signal + Speed camera (speedInfoType=5, cameraSafetyAlert3)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 1 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 70 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 5 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert3", stReal, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 160 warnDistUnderDec: 0 warnDistScale: 0", stReal, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() unit1: 15 unit2: 15 unit3: 15", stReal, null);
        CarrotPacket cam4Pkt = buildCarrotPacket(stReal);
        if (cam4Pkt.nSdiType != 0 || cam4Pkt.nSdiSpeedLimit != 70 || cam4Pkt.nSdiDist != 160) {
            throw new AssertionError("Gen5W 70km/h signal+speed camera mismatch: " + cam4Pkt.toJson());
        }

        // Passing the camera (speedInfoType=0, cameraSafetyAlert0, warnDistOverDec=65535)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stReal, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 65535 warnDistUnderDec: 15 warnDistScale: 15", stReal, null);
        CarrotPacket camClearPkt = buildCarrotPacket(stReal);
        if (camClearPkt.nSdiType != -1 || camClearPkt.nSdiSpeedLimit != 0 || camClearPkt.nSdiDist != -1) {
            throw new AssertionError("Gen5W camera clear mismatch: " + camClearPkt.toJson());
        }

        // 1d. Test Gen5W DisplayType=0x43 (straight road-following after completing a turn) + Direction=1912.5 invalid sentinel
        //     + empty UTF-16LI crossroad clear + updateTBTSubInfo2C distToPoint1=2.0km / distToPoint2=280m + SubInfo TimeType=2 (00:15)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 2 setDestStatus: 1 offRouteStatus: 0 nextTurnType1: 0 naviValidity: 0 nextTurnDist1: 4095 curLinkCntLane: 4 curRoadClass: 4 nextTurnType2: 0 nextTurnDist2: 4095", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] DisplayType = 0x43", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 1912.5", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Distance = 2.0 km", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] sendCluster_H_U_Navi_T_TurnName() UTF-16LI = ", stReal, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateRemainDis() remained_distance: 65535 scale_unit: 15 under_decimal: 15 nv_display_TG: 0", stReal, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTSubInfo2C() distToPoint1_unit: 1 distToPoint1_F: 0 distToPoint1_I: 2 distToPoint2_unit: 0 distToPoint2_F: 0 distToPoint2_I: 280 distToPoint3_unit: 0 distToPoint3_F: 0 distToPoint3_I: 20", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Sub Info - 0x4D] Distance To Destination = 2.3km", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Sub Info - 0x4D] TimeType = 2", stReal, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Sub Info - 0x4D] Time = 00:15", stReal, null);
        CarrotPacket straightPkt = buildCarrotPacket(stReal);
        if (straightPkt.nTBTTurnType != 51 || straightPkt.nTBTDist != 2000 || !"직진 주행".equals(straightPkt.szTBTMainText)) {
            throw new AssertionError("DisplayType=0x43 straight guidance mismatch: " + straightPkt.toJson());
        }
        if (straightPkt.nTBTDistNext != 280 || straightPkt.nGoPosDist != 2300 || straightPkt.nGoPosTime != 900) {
            throw new AssertionError("SubInfo2 distToPoint2 / SubInfo TimeType=2 mismatch: " + straightPkt.toJson());
        }

        // 1e. Regression: verbatim Gen5W real-vehicle lines (2026-10-27 drive). SCC_HU_Navi_P is all-1s for the whole drive
        //     (offRouteStatus=7, nextTurnType1/2=31, curLinkCntLane=15). Previously this (a) blocked ALL TBT output via
        //     offRouteStatus!=0 and (b) once unblocked, mapped nextTurnType=31 to U-turn (14) on straight roads.
        NavState stDrive = new NavState();
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 7 setDestStatus: 3 offRouteStatus: 7 nextTurnType1: 31 naviValidity: 7 nextTurnDist1: 4095 nextTurnDist2: 4095 curLinkCntLane: 15 curRoadClass: 15 curLinkClass: 15 nextTurnType2: 31 msgGroupNum2: 7 nextCamType: 15 nextCamDist: 1023 nextCamSpdLimit: 15 rangeCamInfo: 7 rangeCamDist: 65535 rangeCamSpdLimit: 15 rangeCamAvgMovingSpd: 255 msgGroupNum3: 7 msgGroupNum4: 7 msgGroupNum5: 7 frontPosUpdate: 3 msgGroupNum6: 7 curTrafLength: 16383 nextTrafDistance: 16383 nextPosTraffic: 15 curPosTraffic: 15", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] DisplayType = 0x43", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 1912.5", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Distance = 400.0 m", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] BarGraphLevel = Invalid", stDrive, null);
        parseLogcatLine("D/NavigationCluster( 1235): updateTBTSubInfo() distance: 2.7 unit: 1", stDrive, null);
        CarrotPacket driveStraight = buildCarrotPacket(stDrive);
        if (driveStraight.nTBTTurnType != 51 || driveStraight.nTBTDist != 400 || driveStraight.nGoPosDist != 2700) {
            throw new AssertionError("Real drive: straight 0x43 must be 51/400m with offRouteStatus=7 / nextTurnType1=31: " + driveStraight.toJson());
        }
        if (driveStraight.nTBTTurnTypeNext == 14) {
            throw new AssertionError("Real drive: nextTurnType2=31 sentinel must not become U-turn: " + driveStraight.toJson());
        }
        if (driveStraight.nTBTNextRoadWidth != 9) {
            throw new AssertionError("Real drive: curLinkCntLane=15 sentinel must not set road width: " + driveStraight.toJson());
        }

        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] DisplayType = 0xd", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 90.0", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Distance = 300.0 m", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] BarGraphLevel = 90%", stDrive, null);
        parseLogcatLine("D/ClusterService(  555): updateTPCrossroadName()::crossroadname is 2순환로", stDrive, null);
        CarrotPacket driveRight = buildCarrotPacket(stDrive);
        if (driveRight.nTBTTurnType != 13 || driveRight.nTBTDist != 300 || !"2순환로".equals(driveRight.szTBTMainText)) {
            throw new AssertionError("Real drive: right turn 0xd/90deg mismatch: " + driveRight.toJson());
        }

        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 270.0", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Distance = 260.0 m", stDrive, null);
        CarrotPacket driveLeft = buildCarrotPacket(stDrive);
        if (driveLeft.nTBTTurnType != 12 || driveLeft.nTBTDist != 260) {
            throw new AssertionError("Real drive: left turn 0xd/270deg mismatch: " + driveLeft.toJson());
        }

        // TURN display with invalid direction must not default to a right turn (nor to U-turn via the 31 sentinel)
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] Direction = 1912.5", stDrive, null);
        CarrotPacket driveBadDir = buildCarrotPacket(stDrive);
        if (driveBadDir.nTBTTurnType != 51) {
            throw new AssertionError("Real drive: TURN with invalid direction must be 51: " + driveBadDir.toJson());
        }

        // An explicit OFF ROUTE (1) must still suppress TBT; returning to on-route (0) restores it
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 2 setDestStatus: 1 offRouteStatus: 1 nextTurnType1: 31 nextTurnType2: 31", stDrive, null);
        if (buildCarrotPacket(stDrive).nTBTTurnType != -1) {
            throw new AssertionError("offRouteStatus=1 must suppress TBT");
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 2 setDestStatus: 1 offRouteStatus: 0 nextTurnType1: 31 nextTurnType2: 31", stDrive, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [IL TBT Info - 0x4E] DisplayType = 0x3", stDrive, null);
        CarrotPacket driveArrive = buildCarrotPacket(stDrive);
        if (driveArrive.nTBTTurnType != 201) {
            throw new AssertionError("Real drive: ARRIVED 0x3 must be 201: " + driveArrive.toJson());
        }
        if (mapSccTurnTypeToCarrot(31) != -1 || normalizeSccTurnType(31) != 0 || normalizeOffRouteStatus(7) != 0) {
            throw new AssertionError("SCC all-1s sentinel normalization mismatch");
        }

        // 2. Test Section Control + Average Speed (SCC_HU_Navi_P)
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 1 setDestStatus: 1 rangeCamInfo: 1 rangeCamDist: 6840 rangeCamSpdLimit: 10 rangeCamAvgMovingSpd: 94", st, null);
        CarrotPacket secPkt = buildCarrotPacket(st);
        if (secPkt.nSdiType != 4 || secPkt.nSdiBlockType != 2 || secPkt.nSdiBlockDist != 6840
                || secPkt.nSdiBlockSpeed != 100 || secPkt.nSdiBlockAverageSpeed != 94) {
            throw new AssertionError("Section control SDI mismatch: " + secPkt.toJson());
        }

        // 2b. Test Gen5W Section Speed Enforcement across all 3 phases (Start -> Mid-Section -> End -> Clear)
        //     where SCC_HU_Navi_P has all-1s sentinels (rangeCamInfo=7, rangeCamDist=65535)
        NavState stSec = new NavState();
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateSCC_HU_Navi_P() msgGroupNum1: 2 setDestStatus: 1 offRouteStatus: 0 rangeCamInfo: 7 rangeCamDist: 65535 rangeCamSpdLimit: 15 rangeCamAvgMovingSpd: 0", stSec, null);
        // Phase 1: Approaching section start camera (speedLimit: 100, speedInfoType: 4 or popupInfo: 1)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 1 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 100 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 4 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert4", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 420 warnDistUnderDec: 0 warnDistScale: 0", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() unit1: 15 unit2: 15 unit3: 15", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupInfo: 1 popupDistOverDec: 8 popupDistUnderDec: 4", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupDistScale: 1", stSec, null);
        CarrotPacket secStartPkt = buildCarrotPacket(stSec);
        if (secStartPkt.nSdiType != 4 || secStartPkt.nSdiBlockType != 2 || secStartPkt.nSdiSpeedLimit != 100
                || secStartPkt.nSdiBlockSpeed != 100 || secStartPkt.nSdiBlockDist != 8400) {
            throw new AssertionError("Gen5W section start mismatch: " + secStartPkt.toJson());
        }

        // Phase 2: Driving inside section zone (start camera passed -> speedLimit: 0, speedInfoType: 0, warnDistOverDec: 65535,
        //          while [POSInfo] RangeSpeed = 96 and popupDist = 5.2km remain active)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 65535 warnDistUnderDec: 15 warnDistScale: 15", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupInfo: 1 popupDistOverDec: 5 popupDistUnderDec: 2", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupDistScale: 1", stSec, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [POSInfo] RangeSpeed = 96", stSec, null);
        CarrotPacket secMidPkt = buildCarrotPacket(stSec);
        if (secMidPkt.nSdiType != 4 || secMidPkt.nSdiBlockType != 2 || secMidPkt.nSdiSpeedLimit != 100
                || secMidPkt.nSdiBlockSpeed != 100 || secMidPkt.nSdiBlockDist != 5200 || secMidPkt.nSdiBlockAverageSpeed != 96) {
            throw new AssertionError("Gen5W section mid-zone (popup + RangeSpeed) mismatch: " + secMidPkt.toJson());
        }

        // Phase 3: Approaching section end camera (speedInfoType: 1, cameraSafetyAlert1, speedLimit: 100, warnDistOverDec: 280, RangeSpeed = 95)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 1 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 100 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 280 warnDistUnderDec: 0 warnDistScale: 0", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupInfo: 0 popupDistOverDec: 65535 popupDistUnderDec: 15", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() popupDistScale: 15", stSec, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [POSInfo] RangeSpeed = 95", stSec, null);
        CarrotPacket secEndPkt = buildCarrotPacket(stSec);
        if (secEndPkt.nSdiType != 4 || secEndPkt.nSdiBlockType != 2 || secEndPkt.nSdiSpeedLimit != 100
                || secEndPkt.nSdiBlockDist != 280 || secEndPkt.nSdiBlockAverageSpeed != 95) {
            throw new AssertionError("Gen5W section end camera mismatch: " + secEndPkt.toJson());
        }

        // Phase 4: Passing section end camera (RangeSpeed = 0, speedLimit = 0, warnDistOverDec = 65535)
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stSec, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 65535 warnDistUnderDec: 15 warnDistScale: 15", stSec, null);
        parseLogcatLine("I/Java_Layer( 1235): [Cluster] [POSInfo] RangeSpeed = 0", stSec, null);
        CarrotPacket secClearPkt = buildCarrotPacket(stSec);
        if (secClearPkt.nSdiType != -1 || secClearPkt.nSdiBlockType != -1 || secClearPkt.nSdiBlockAverageSpeed != 0) {
            throw new AssertionError("Gen5W section clear mismatch: " + secClearPkt.toJson());
        }

        // 2c. Full-screen dashboard pure helpers (icon paths, turn icon mapping, formatting)
        for (String key : StatusDashboardOverlay.ICON_KEYS) {
            List<Object[]> cmds = StatusDashboardOverlay.parseIconSpec(StatusDashboardOverlay.iconSpec(key));
            if (cmds.isEmpty()) throw new AssertionError("Empty icon path: " + key);
            for (Object[] c : cmds) {
                for (float v : (float[]) c[1]) {
                    if (v < 0f || v > 24f) throw new AssertionError("Icon '" + key + "' coordinate out of 24x24 grid: " + v);
                }
            }
        }
        if (!"right".equals(StatusDashboardOverlay.turnIconKey(13)) || !"left".equals(StatusDashboardOverlay.turnIconKey(12))
                || !"uturn".equals(StatusDashboardOverlay.turnIconKey(14)) || !"straight".equals(StatusDashboardOverlay.turnIconKey(51))
                || !"slight_right".equals(StatusDashboardOverlay.turnIconKey(101)) || !"slight_left".equals(StatusDashboardOverlay.turnIconKey(7))
                || !"roundabout".equals(StatusDashboardOverlay.turnIconKey(131)) || !"flag".equals(StatusDashboardOverlay.turnIconKey(201))
                || !"toll".equals(StatusDashboardOverlay.turnIconKey(153))) {
            throw new AssertionError("Dashboard turn icon mapping mismatch");
        }
        if (!"300 m".equals(StatusDashboardOverlay.fmtDist(300)) || !"2.0 km".equals(StatusDashboardOverlay.fmtDist(2000))
                || !"1.2 km".equals(StatusDashboardOverlay.fmtDist(1240))) {
            throw new AssertionError("Dashboard distance format mismatch: " + StatusDashboardOverlay.fmtDist(1240));
        }
        if (!"완료".equals(StatusDashboardOverlay.stripLeadingSymbols("✅ 완료"))
                || !"GitHub".equals(StatusDashboardOverlay.stripLeadingSymbols("⚠️ GitHub"))
                || !"".equals(StatusDashboardOverlay.cleanGuideText("0xd"))
                || !"2순환로".equals(StatusDashboardOverlay.cleanGuideText("2순환로"))) {
            throw new AssertionError("Dashboard text cleanup mismatch");
        }

        // 3. Test DNS query builder
        byte[] dnsPkt = buildDnsQueryPacket("raw.githubusercontent.com");
        if (dnsPkt.length < 30) {
            throw new AssertionError("DNS query packet too short");
        }

        // 4. Test MAP button 3-press detector with realistic dual-line ivi_mode_broadcast & ModeKeyDispatcher events
        long t0 = 100000L;
        if (checkMapShortcutLine("I/ivi_mode_broadcast(  524): [1004,KEYCODE_SHORTCUT_MAP]", t0)) {
            throw new AssertionError("Should not trigger on 1st press");
        }
        if (checkMapShortcutLine("I/ivi_mode_broadcast(  524): [com.hkmc.intent.action.MAP_SHORTCUT,2,3]", t0 + 50L)) {
            throw new AssertionError("Should debounce 2nd line of 1st press");
        }
        if (checkMapShortcutLine("V/ModeKeyDispatcher(  524): KeyEvent { action=ACTION_UP, keyCode=KEYCODE_SHORTCUT_MAP }", t0 + 210L)) {
            throw new AssertionError("Should ignore ACTION_UP line");
        }
        if (checkMapShortcutLine("I/ivi_mode_broadcast(  524): [1004,KEYCODE_SHORTCUT_MAP]", t0 + 380L)) {
            throw new AssertionError("Should not trigger on 2nd press");
        }
        if (checkMapShortcutLine("I/ivi_mode_broadcast(  524): [com.hkmc.intent.action.MAP_SHORTCUT,2,3]", t0 + 430L)) {
            throw new AssertionError("Should debounce 2nd line of 2nd press");
        }
        if (!checkMapShortcutLine("I/ivi_mode_broadcast(  524): [1004,KEYCODE_SHORTCUT_MAP]", t0 + 760L)) {
            throw new AssertionError("Should trigger on 3rd MAP press!");
        }

        // 5. Test carrot-wip compatibility: GPS freshness expiration, heading < 360 normalization, goalPosX/Y, wlan0 subnet helpers
        NavState stGps = new NavState();
        long tGps = 500000L;
        parseLogcatLine("D/ BrdCast( 1168): action:Intent { act=com.hkmc.telematics.gis.action.NAVI_GPS_CHANGED } [BrdCast]Bundle[{LAT=37.497942, LON=127.027621, HEADING=360.0, ADMINNAME=테헤란로}]", stGps, null, tGps);
        stGps.bGuid = true;
        stGps.displayTypeCode = 13;
        stGps.destName = "서울역";

        CarrotPacket gpsFreshPkt = buildCarrotPacket(stGps, tGps + 1000L);
        if (Math.abs(gpsFreshPkt.vpPosPointLat - 37.497942) > 1e-6
                || Math.abs(gpsFreshPkt.vpPosPointLon - 127.027621) > 1e-6
                || gpsFreshPkt.nPosAngle != 0.0) {
            throw new AssertionError("Fresh GPS / normalized heading mismatch: " + gpsFreshPkt.toJson());
        }
        String freshJson = gpsFreshPkt.toJson();
        if (freshJson.contains("\"nPosAngle\":360.0")) {
            throw new AssertionError("nPosAngle must never serialize as 360.0: " + freshJson);
        }
        if (!freshJson.contains("\"goalPosX\":0.000000,\"goalPosY\":0.000000,\"szGoalName\":\"서울역\"")) {
            throw new AssertionError("goalPosX/goalPosY/szGoalName serialization mismatch: " + freshJson);
        }
        if (normalizeHeadingDeg(359.96) != 0.0 || normalizeHeadingDeg(359.94) != 359.9) {
            throw new AssertionError("Heading normalization edge case mismatch");
        }

        CarrotPacket gpsExpiredPkt = buildCarrotPacket(stGps, tGps + 2600L);
        if (gpsExpiredPkt.vpPosPointLat != 0.0 || gpsExpiredPkt.vpPosPointLon != 0.0) {
            throw new AssertionError("Expired GPS must fall back to 0.0: " + gpsExpiredPkt.toJson());
        }

        parseLogcatLine("D/ BrdCast( 1168): action:Intent { act=com.hkmc.telematics.gis.action.NAVI_GPS_CHANGED } [BrdCast]Bundle[{LAT=37.500000, LON=127.030000, HEADING=180.0}]", stGps, null, tGps + 3000L);
        if (!isGpsFresh(stGps, tGps + 3100L)) {
            throw new AssertionError("GPS should be fresh after valid update");
        }
        parseLogcatLine("D/ BrdCast( 1168): action:Intent { act=com.hkmc.telematics.gis.action.NAVI_GPS_CHANGED } [BrdCast]Bundle[{LAT=0.0, LON=0.0}]", stGps, null, tGps + 3200L);
        if (isGpsFresh(stGps, tGps + 3200L)) {
            throw new AssertionError("Zero coordinates must invalidate GPS freshness immediately");
        }

        if (!"192.168.0.255".equals(computeIpv4Broadcast("192.168.0.1", 24))
                || !"10.42.0.255".equals(computeIpv4Broadcast("10.42.0.58", 24))
                || !"172.20.10.15".equals(computeIpv4Broadcast("172.20.10.4", 28))) {
            throw new AssertionError("IPv4 broadcast computation mismatch");
        }
        if (isValidRemotePeerIp("192.168.0.1", "192.168.0.1")
                || !isValidRemotePeerIp("192.168.0.1", "192.168.0.25")
                || isValidRemotePeerIp("192.168.0.25", "192.168.0.25")) {
            throw new AssertionError("Remote peer IP filtering mismatch");
        }

        // 6. Test OEM DestinationInfo / Route_Guide_Status, OSRM polyline5, & TCP 7709 sync
        if (Math.abs(normalizeNaviCoord(37.49790) - 37.49790) > 1e-6
                || Math.abs(normalizeNaviCoord(37.49790 * 360000.0) - 37.49790) > 1e-6
                || Math.abs(normalizeNaviCoord(127.02764 * 360000.0) - 127.02764) > 1e-6
                || normalizeNaviCoord(0.0) != 0.0) {
            throw new AssertionError("normalizeNaviCoord centi-arcsecond conversion mismatch");
        }

        NavState stRoute = new NavState();
        stRoute.lat = 37.49000;
        stRoute.lon = 127.02000;
        stRoute.lastGpsFixMs = System.currentTimeMillis();
        stRoute.remainDistM = 1500;
        stRoute.remainTimeSec = 180;
        parseLogcatLine("BrdCast: com.mnsoft.navi.GuidStatus Bundle[{bGuid=true}]", stRoute, null);
        parseLogcatLine("BrdCast: com.mnsoft.navi.action.Route_Guide_Status Bundle[{ROUTE_GUIDE_STATE=1}]", stRoute, null);
        parseLogcatLine(
                "BrdCast: com.mnsoft.navi.action.DestinationInfo extras=Bundle[{"
                        + "LON=" + (127.02764 * 360000.0)
                        + ", LAT=" + (37.49790 * 360000.0)
                        + ", LON.waypoint1=127.03000, LAT.waypoint1=37.50000, Passed.waypoint1=false"
                        + ", LON.waypoint2=127.03500, LAT.waypoint2=37.50500, Passed.waypoint2=true"
                        + ", PoiName=강남역 2번 출구, 테헤란로}]",
                stRoute, null);
        if (Math.abs(stRoute.destLat - 37.49790) > 1e-5
                || Math.abs(stRoute.destLon - 127.02764) > 1e-5
                || !"강남역 2번 출구, 테헤란로".equals(stRoute.destPoiName)) {
            throw new AssertionError("DestinationInfo parsing mismatch: poi=" + stRoute.destPoiName
                    + " lat=" + stRoute.destLat + " lon=" + stRoute.destLon);
        }
        List<double[]> activeWps = stRoute.getActiveWaypointsLocked();
        if (activeWps.size() != 1
                || Math.abs(activeWps.get(0)[0] - 127.03000) > 1e-5
                || Math.abs(activeWps.get(0)[1] - 37.50000) > 1e-5) {
            throw new AssertionError("Active waypoint filtering mismatch: size=" + activeWps.size());
        }
        CarrotPacket pktRoute = buildCarrotPacket(stRoute);
        if (Math.abs(pktRoute.goalPosX - 127.02764) > 1e-5
                || Math.abs(pktRoute.goalPosY - 37.49790) > 1e-5
                || !"강남역 2번 출구, 테헤란로".equals(pktRoute.szGoalName)) {
            throw new AssertionError("CarrotPacket goalPosX/Y or szGoalName fallback mismatch");
        }
        parseLogcatLine("BrdCast: com.mnsoft.navi.action.Route_Guide_Status Bundle[{ROUTE_GUIDE_STATE=0}]", stRoute, null);
        if (stRoute.destLat != 0.0 || stRoute.destLon != 0.0 || !stRoute.getActiveWaypointsLocked().isEmpty()) {
            throw new AssertionError("Route_Guide_Status=0 must clear destination & waypoints");
        }
        parseLogcatLine(
                "BrdCast: com.mnsoft.navi.action.DestinationInfo extras=Bundle[{LON=127.02764, LAT=37.49790, PoiName=StaleCancel}]",
                stRoute, null);
        if (stRoute.destLat != 0.0 || stRoute.destLon != 0.0) {
            throw new AssertionError("DestinationInfo must be ignored when ROUTE_GUIDE_STATE=0 even if remainDistM>0");
        }
        NavState stIdle = new NavState();
        parseLogcatLine(
                "BrdCast: com.mnsoft.navi.action.DestinationInfo extras=Bundle[{LON=127.02764, LAT=37.49790, PoiName=StaleBoot}]",
                stIdle, null);
        if (stIdle.destLat != 0.0 || stIdle.destLon != 0.0) {
            throw new AssertionError("DestinationInfo must be ignored when routeGuideState=-1 and idle");
        }

        String osrmUrl = buildOsrmDrivingUrl(OSRM_BASE_URLS[0], 37.49000, 127.02000, activeWps, 37.49790, 127.02764);
        if (!osrmUrl.contains("127.020000,37.490000;127.030000,37.500000;127.027640,37.497900?overview=full&geometries=polyline")) {
            throw new AssertionError("OSRM URL format mismatch: " + osrmUrl);
        }

        String sampleOsrmJson = "{\"code\":\"Ok\",\"routes\":[{\"geometry\":\"{xzcFwaifW?CCMMDKBWFg@PYJcA^mAb@_A^IBw@XiBr@aCv@_@JsAf@cAd@}@\\\\gA^}D~AeA`@eA^g@X?q@COYsA\\\\M\"}]}";
        List<double[]> decodedPts = parseOsrmRoutePolyline(sampleOsrmJson);
        if (decodedPts.size() <= 10) {
            throw new AssertionError("OSRM polyline5 decode count too small: " + decodedPts.size());
        }
        double[] firstPt = decodedPts.get(0);
        double[] lastPt = decodedPts.get(decodedPts.size() - 1);
        if (Math.abs(firstPt[0] - 127.02764) > 0.001 || Math.abs(firstPt[1] - 37.49790) > 0.001
                || Math.abs(lastPt[0] - 127.02542) > 0.001 || Math.abs(lastPt[1] - 37.50450) > 0.001) {
            throw new AssertionError("OSRM polyline5 endpoint mismatch: first=("
                    + firstPt[0] + "," + firstPt[1] + ") last=(" + lastPt[0] + "," + lastPt[1] + ")");
        }

        List<double[]> bigRoute = new ArrayList<double[]>(5000);
        for (int i = 0; i < 5000; i++) {
            bigRoute.add(new double[]{127.0 + i * 0.0001, 37.5 + i * 0.0001});
        }
        List<double[]> limitedBig = limitRoutePoints(bigRoute, NAVI_ROUTE_MAX_POINTS);
        if (limitedBig.size() != NAVI_ROUTE_MAX_POINTS
                || Math.abs(limitedBig.get(0)[0] - 127.0) > 1e-6
                || Math.abs(limitedBig.get(limitedBig.size() - 1)[0] - bigRoute.get(4999)[0]) > 1e-6) {
            throw new AssertionError("limitRoutePoints failed for 5000->4096");
        }

        byte[] routePayload = encodeCarrotRoutePayload(decodedPts);
        byte[] clearPayload = encodeCarrotRoutePayload(null);
        ByteBuffer checkBuf = ByteBuffer.wrap(routePayload).order(ByteOrder.BIG_ENDIAN);
        int encodedDataLen = checkBuf.getInt();
        float encLon0 = checkBuf.getFloat();
        float encLat0 = checkBuf.getFloat();
        if (routePayload.length != 4 + decodedPts.size() * 8
                || encodedDataLen != decodedPts.size() * 8
                || Math.abs(encLon0 - (float) firstPt[0]) > 1e-5f
                || Math.abs(encLat0 - (float) firstPt[1]) > 1e-5f
                || clearPayload.length != 4
                || (clearPayload[0] | clearPayload[1] | clearPayload[2] | clearPayload[3]) != 0) {
            throw new AssertionError("encodeCarrotRoutePayload binary format mismatch");
        }

        double onRouteDist = minDistanceToPolylineMeters(firstPt[1], firstPt[0], decodedPts);
        double offRouteDist = minDistanceToPolylineMeters(firstPt[1] + 0.003, firstPt[0] + 0.003, decodedPts);
        if (onRouteDist > 5.0 || offRouteDist < 150.0) {
            throw new AssertionError("minDistanceToPolylineMeters mismatch: on=" + onRouteDist + " off=" + offRouteDist);
        }

        final ServerSocket testSrv = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
        testSrv.setSoTimeout(5000);
        final List<byte[]> receivedTcp = Collections.synchronizedList(new ArrayList<byte[]>());
        Thread srvThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    for (int k = 0; k < 2; k++) {
                        Socket c = testSrv.accept();
                        c.setSoTimeout(2000);
                        byte[] data = readAllBytes(c.getInputStream());
                        receivedTcp.add(data);
                        c.close();
                    }
                } catch (Exception ignored) {
                }
            }
        }, "TestTcp7709");
        srvThread.setDaemon(true);
        srvThread.start();
        int srvPort = testSrv.getLocalPort();
        boolean sent1 = sendRouteToCommaTcp7709("127.0.0.1", srvPort, routePayload, 1500, 1500);
        boolean sent2 = sendRouteToCommaTcp7709("127.0.0.1", srvPort, clearPayload, 1500, 1500);
        srvThread.join(3000);
        try { testSrv.close(); } catch (Exception ignored) {}
        if (!sent1 || !sent2 || receivedTcp.size() != 2
                || !Arrays.equals(routePayload, receivedTcp.get(0))
                || !Arrays.equals(clearPayload, receivedTcp.get(1))) {
            throw new AssertionError("Loopback TCP 7709 route transfer mismatch");
        }

        // 7. Test v1.3.0 real-vehicle extra prefix, ROUTE_GUIDE_STATE=3, LocationManager GPS, & DisplayType cleanup
        NavState stRealDest = new NavState();
        stRealDest.remainDistM = 7200;
        stRealDest.remainTimeSec = 480;
        parseLogcatLine("BrdCast: com.mnsoft.navi.action.Route_Guide_Status Bundle[{ROUTE_GUIDE_STATE=3}]", stRealDest, null);
        parseLogcatLine(
                "BrdCast: com.mnsoft.navi.action.DestinationInfo Bundle[{"
                        + "com.mnsoft.navi.action.extra.LON=127.48952, "
                        + "com.mnsoft.navi.action.extra.LAT=36.63581, "
                        + "com.mnsoft.navi.action.extra.Address=충북 청주시 서원구 2순환로1814번길 67, "
                        + "com.mnsoft.navi.action.extra.LON.waypoint1=127.47100, "
                        + "com.mnsoft.navi.action.extra.LAT.waypoint1=36.62500, "
                        + "com.mnsoft.navi.action.extra.Passed.waypoint1=false}]",
                stRealDest, null);
        CarrotPacket pktRealDest = buildCarrotPacket(stRealDest);
        if (Math.abs(pktRealDest.goalPosX - 127.48952) > 1e-5
                || Math.abs(pktRealDest.goalPosY - 36.63581) > 1e-5
                || !"충북 청주시 서원구 2순환로1814번길 67".equals(pktRealDest.szGoalName)
                || stRealDest.getActiveWaypointsLocked().size() != 1) {
            throw new AssertionError("v1.3.0 prefixed DestinationInfo / ROUTE_GUIDE_STATE=3 mismatch: " + pktRealDest.toJson());
        }

        NavState stLoc = new NavState();
        long tLocNow = System.currentTimeMillis();
        long sysNs = 100_000_000_000L;
        boolean okFresh = applyLocationValues(stLoc, 36.63581, 127.48952, 0.0f, 240.0f, 12.5f,
                sysNs - 1_000_000_000L, sysNs, "gps", tLocNow, null);
        CarrotPacket pktLoc = buildCarrotPacket(stLoc, tLocNow + 100L);
        boolean okStale = applyLocationValues(stLoc, 37.0, 127.0, 90.0f, 0.0f, 0.0f,
                sysNs - 25_000_000_000L, sysNs, "gps", tLocNow + 200L, null);
        if (!okFresh || okStale
                || Math.abs(pktLoc.vpPosPointLat - 36.63581) > 1e-5
                || Math.abs(pktLoc.vpPosPointLon - 127.48952) > 1e-5
                || Math.abs(pktLoc.nPosAngle - 240.0) > 1e-3
                || Math.abs(stLoc.lat - 36.63581) > 1e-5) {
            throw new AssertionError("v1.3.0 applyLocationValues fresh/stale mismatch: " + pktLoc.toJson());
        }

        NavState stDisp = new NavState();
        parseDumpsysCluster("Navigation Cluster:\n  OperationStatus = 1\n  TBT Info:\n    Display Type  = Unknown display type(0x42)\n    Distance      = 400.0 METER\n", stDisp);
        CarrotPacket p42 = buildCarrotPacket(stDisp);
        if (p42.nTBTTurnType != 51 || !"직진 주행".equals(p42.szTBTMainText)) {
            throw new AssertionError("Unknown display type(0x42) cleanup mismatch: " + p42.toJson());
        }
        parseDumpsysCluster("Navigation Cluster:\n  OperationStatus = 1\n  TBT Info:\n    Display Type  = Unknown display type(0x72)\n    Distance      = 400.0 METER\n", stDisp);
        CarrotPacket p72 = buildCarrotPacket(stDisp);
        if (p72.nTBTTurnType != 51 || !"목적지 방향".equals(p72.szTBTMainText)) {
            throw new AssertionError("Unknown display type(0x72) cleanup mismatch: " + p72.toJson());
        }
        parseDumpsysCluster("Navigation Cluster:\n  OperationStatus = 1\n  TBT Info:\n    Display Type  = DIRECTION TO DESTINATION\n    Distance      = 400.0 METER\n", stDisp);
        CarrotPacket pDirDest = buildCarrotPacket(stDisp);
        if (pDirDest.nTBTTurnType != 51 || !"목적지 방향".equals(pDirDest.szTBTMainText)) {
            throw new AssertionError("DIRECTION TO DESTINATION cleanup mismatch: " + pDirDest.toJson());
        }
        if (!"".equals(StatusDashboardOverlay.cleanGuideText("Unknown display type(0x72)"))) {
            throw new AssertionError("cleanGuideText must suppress Unknown display type fallback");
        }

        // 8. Test v1.3.1 0.0km blink / SubInfo2 wipeout guards, OSRM 2nd-turn inference, & GPS/DR status
        if (parseDumpsysSubInfoDistMeters("6.1 METER", 400) != 6100
                || parseDumpsysSubInfoDistMeters("6.0 METER", 400) != 6000
                || parseDumpsysSubInfoDistMeters("50.0 METER", 50) != 50
                || parseDumpsysSubInfoDistMeters("12.4 KILO-METER", 400) != 12400) {
            throw new AssertionError("parseDumpsysSubInfoDistMeters unit-label repair mismatch");
        }

        NavState stBlink = new NavState();
        long tBlink = System.currentTimeMillis();
        parseLogcatLine("BrdCast: com.mnsoft.navi.GuidStatus Bundle[{bGuid=true}]", stBlink, null, tBlink);
        parseLogcatLine("I/Java_Layer( 1370): [Cluster] [IL TBT Info - 0x4E] Distance = 60.0 m", stBlink, null, tBlink);
        parseLogcatLine("D/NavigationCluster( 1370): updateTBTSubInfo() distance: 6.1 unit: 1 arrivalTimeType: 1 hour: 8 min: 30", stBlink, null, tBlink);
        parseLogcatLine("D/ClusterService(  632): NaviCluster.updateTBTSubInfo2C() distToPoint1_unit: 0 distToPoint1_F: 0 distToPoint1_I: 60 distToPoint2_unit: 0 distToPoint2_F: 0 distToPoint2_I: 300", stBlink, null, tBlink);
        parseDumpsysCluster(
                "Navigation Cluster:\n  OperationStatus = 1\n  TBT SubInfo:\n    distance      = 6.1 METER\n    minutes       = 30\n    time type     = 1\n  TBT SubInfo2:\n    next 1        = 0.0 DISTANCE NONE\n    next 2        = 0.0 DISTANCE NONE\n",
                stBlink, tBlink + 500L);
        if (stBlink.remainDistM != 6100 || stBlink.subInfo2Dist2M != 300) {
            throw new AssertionError("Fresh logcat SubInfo/SubInfo2 overwritten by dumpsys: remain="
                    + stBlink.remainDistM + " sub2=" + stBlink.subInfo2Dist2M);
        }

        double dLatStep = 50.0 / 111320.0;
        double dLonStep = 50.0 / (111320.0 * Math.cos(Math.toRadians(37.5)));
        List<double[]> rightPoly = new ArrayList<double[]>();
        List<double[]> leftPoly = new ArrayList<double[]>();
        for (int k = 0; k <= 5; k++) {
            double[] p = new double[]{127.0, 37.5 + k * dLatStep};
            rightPoly.add(p);
            leftPoly.add(p);
        }
        for (int k = 1; k <= 5; k++) {
            rightPoly.add(new double[]{127.0 + k * dLonStep, 37.5 + 5 * dLatStep});
            leftPoly.add(new double[]{127.0 - k * dLonStep, 37.5 + 5 * dLatStep});
        }
        if (inferTurnTypeAtDistanceFromPolyline(37.5, 127.0, rightPoly, 250.0) != 13
                || inferTurnTypeAtDistanceFromPolyline(37.5, 127.0, leftPoly, 250.0) != 12) {
            throw new AssertionError("OSRM 2nd-turn polyline angle inference mismatch");
        }
        try {
            latestRoutePolyline = Collections.emptyList();
            stBlink.lat = 37.5;
            stBlink.lon = 127.0;
            stBlink.lastGpsFixMs = tBlink + 500L;
            stBlink.subInfo2Dist2M = 190;
            CarrotPacket pktUnknownNext = buildCarrotPacket(stBlink, tBlink + 600L);
            if (pktUnknownNext.nextTurnKnown || pktUnknownNext.nTBTTurnTypeNext != 51) {
                throw new AssertionError("Unknown 2nd turn must mark nextTurnKnown=false");
            }
            latestRoutePolyline = rightPoly;
            CarrotPacket pktInferredNext = buildCarrotPacket(stBlink, tBlink + 700L);
            if (!pktInferredNext.nextTurnKnown || pktInferredNext.nTBTTurnTypeNext != 13) {
                throw new AssertionError("Inferred 2nd turn from OSRM polyline must mark right (13): " + pktInferredNext.nTBTTurnTypeNext);
            }
        } finally {
            latestRoutePolyline = Collections.emptyList();
        }

        NavState stGpsUi = new NavState();
        long tGpsUi = System.currentTimeMillis();
        applyLocationValues(stGpsUi, 36.63581, 127.48952, 83.0f, 0.0f, 10.0f, 0L, 0L, "gps", tGpsUi, null, 3, 0);
        if (getGpsStatusState(stGpsUi, tGpsUi + 100L) != 2
                || !"GPS 위성(3D)".equals(formatGpsChipText(stGpsUi, tGpsUi + 100L))
                || !formatGpsDetailText(stGpsUi, tGpsUi + 100L).startsWith("위성(3D) · ")) {
            throw new AssertionError("GPS 3D UI status mismatch: " + formatGpsDetailText(stGpsUi, tGpsUi + 100L));
        }
        applyLocationValues(stGpsUi, 36.65120, 127.51200, 240.0f, 0.0f, 10.0f, 0L, 0L, "gps", tGpsUi, null, 0, 1);
        parseDumpsysCluster("STD SEG E Info:\n  Tunnel = 1\n", stGpsUi, tGpsUi + 50L);
        if (getGpsStatusState(stGpsUi, tGpsUi + 100L) != 1
                || !"GPS 터널 DR".equals(formatGpsChipText(stGpsUi, tGpsUi + 100L))
                || !formatGpsDetailText(stGpsUi, tGpsUi + 100L).startsWith("터널 DR 보정 · ")) {
            throw new AssertionError("Tunnel DR UI status mismatch: " + formatGpsDetailText(stGpsUi, tGpsUi + 100L));
        }
        stGpsUi.inTunnel = false;
        if (!"GPS 추측(DR)".equals(formatGpsChipText(stGpsUi, tGpsUi + 100L))) {
            throw new AssertionError("Urban DR chip text mismatch");
        }
        if (getGpsStatusState(stGpsUi, tGpsUi + 5000L) != 0
                || !"GPS 대기 중".equals(formatGpsChipText(stGpsUi, tGpsUi + 5000L))
                || !"수신 대기 중".equals(formatGpsDetailText(stGpsUi, tGpsUi + 5000L))) {
            throw new AssertionError("Stale GPS waiting UI status mismatch");
        }

        long tTimer0 = 100000L;
        if (StatusDashboardOverlay.shouldAutoClose(tTimer0, false, tTimer0)
                || !"60초 후 닫힘".equals(StatusDashboardOverlay.formatCountdownText(tTimer0, false, StatusDashboardOverlay.AUTO_CLOSE_DURATION_MS, tTimer0))
                || !"42초 후 닫힘".equals(StatusDashboardOverlay.formatCountdownText(tTimer0, false, StatusDashboardOverlay.AUTO_CLOSE_DURATION_MS, tTimer0 + 18000L))) {
            throw new AssertionError("Auto-close countdown normal behavior mismatch");
        }
        if (StatusDashboardOverlay.shouldAutoClose(tTimer0, true, tTimer0 + 300000L)
                || !"42초 · 일시정지".equals(StatusDashboardOverlay.formatCountdownText(tTimer0, true, 42000L, tTimer0 + 300000L))) {
            throw new AssertionError("Auto-close countdown pause behavior mismatch");
        }
        long shownResume = (tTimer0 + 300000L) - (StatusDashboardOverlay.AUTO_CLOSE_DURATION_MS - 42000L);
        if (!"42초 후 닫힘".equals(StatusDashboardOverlay.formatCountdownText(shownResume, false, 42000L, tTimer0 + 300000L))
                || !"32초 후 닫힘".equals(StatusDashboardOverlay.formatCountdownText(shownResume, false, 42000L, tTimer0 + 310000L))
                || !StatusDashboardOverlay.shouldAutoClose(shownResume, false, tTimer0 + 342000L)) {
            throw new AssertionError("Auto-close countdown resume behavior mismatch");
        }
        long tReopen = tTimer0 + 400000L;
        if (!"60초 후 닫힘".equals(StatusDashboardOverlay.formatCountdownText(tReopen, false, StatusDashboardOverlay.AUTO_CLOSE_DURATION_MS, tReopen))
                || !StatusDashboardOverlay.shouldAutoClose(tReopen, false, tReopen + 60000L)) {
            throw new AssertionError("Auto-close countdown reopen reset mismatch");
        }

        // Dashboard v2: top-bar GPS chip, connection tile, settings diagnostics and overall health chip
        NavState stV2 = new NavState();
        long nowV2 = System.currentTimeMillis();
        applySvStatus(stV2, 13, new float[]{32.5f, 41.0f, 28.0f}, 0x1F, 0x0F, nowV2);
        stV2.lat = 36.63581;
        stV2.lon = 127.48952;
        stV2.headingDeg = 83.0;
        stV2.lastGpsFixMs = nowV2;
        stV2.gpsFixStatus = 3;
        if (!"9기".equals(formatGpsSatUsedText(stV2, nowV2 + 50L))
                || !"위성 3D · 9기".equals(formatGpsTileValue(stV2, nowV2 + 50L))
                || !"사용 9 / 관측 13기 · 최대 신호 41 dB".equals(formatGpsTileSub(stV2, nowV2 + 50L))
                || gpsSatMeterPct(stV2, nowV2 + 50L) != 69
                || !"위성 3D · 사용 9 / 관측 13기 · 41 dB-Hz".equals(formatGpsDiagStatus(stV2, nowV2 + 50L))
                || !"36.6358, 127.4895 · 83°".equals(formatGpsPosition(stV2, nowV2 + 50L))) {
            throw new AssertionError("Dashboard v2 3D GPS texts mismatch: " + formatGpsTileSub(stV2, nowV2 + 50L));
        }
        applySvStatus(stV2, 12, new float[]{18.0f}, 0, 0, nowV2);
        stV2.gpsFixStatus = 0;
        stV2.gpsDrStatus = 1;
        stV2.inTunnel = true;
        if (!"0기".equals(formatGpsSatUsedText(stV2, nowV2 + 50L))
                || !"터널 DR · 0기".equals(formatGpsTileValue(stV2, nowV2 + 50L))
                || !"차속과 방향으로 위치 추정".equals(formatGpsTileSub(stV2, nowV2 + 50L))) {
            throw new AssertionError("Dashboard v2 tunnel DR GPS texts mismatch: " + formatGpsTileValue(stV2, nowV2 + 50L));
        }
        NavState stWait = new NavState();
        applySvStatus(stWait, 5, null, 0, 0, nowV2);
        if (!"대기 중 · 0/5기".equals(formatGpsTileValue(stWait, nowV2 + 50L))
                || !"관측 5기 · 위치 고정 전".equals(formatGpsTileSub(stWait, nowV2 + 50L))
                || !"-".equals(formatGpsPosition(stWait, nowV2 + 50L))
                || !"--".equals(formatGpsSatUsedText(new NavState(), nowV2))) {
            throw new AssertionError("Dashboard v2 waiting GPS texts mismatch: " + formatGpsTileValue(stWait, nowV2 + 50L));
        }
        if (computeDashHealth(true, true, 2) != 0 || computeDashHealth(true, true, 1) != 0
                || computeDashHealth(true, false, 2) != 1 || computeDashHealth(true, true, 0) != 1
                || computeDashHealth(false, true, 2) != 2) {
            throw new AssertionError("Dashboard v2 health chip mapping mismatch");
        }

        NavState stSat = new NavState();
        GpsStatusBinder binder = new GpsStatusBinder(stSat, null);
        binder.onSvStatusChanged(13, new int[13], new float[]{32.5f, 41.0f, 28.0f},
                new float[13], new float[13], 0, 0, 0x1F, 0x0F);
        long nowSat = System.currentTimeMillis();
        stSat.lat = 36.63581;
        stSat.lon = 127.48952;
        stSat.headingDeg = 83.0;
        stSat.lastGpsFixMs = nowSat;
        stSat.gpsFixStatus = 3;
        if (stSat.gpsSatUsed != 9 || stSat.gpsSatInView != 13 || Math.abs(stSat.gpsMaxSnr - 41.0f) > 0.01f
                || !"GPS 위성(3D) · 9기".equals(formatGpsChipText(stSat, nowSat + 100L))
                || !formatGpsDetailText(stSat, nowSat + 100L).startsWith("위성(3D · 9/13기) · ")) {
            throw new AssertionError("SV bitmask / 3D sat format mismatch: " + formatGpsDetailText(stSat, nowSat + 100L));
        }
        binder.onSvStatusChanged(12, new int[12], new float[]{18.0f}, new float[12], new float[12], 0, 0, 0, 0);
        stSat.lastGpsFixMs = System.currentTimeMillis();
        stSat.gpsFixStatus = 0;
        stSat.gpsDrStatus = 1;
        stSat.inTunnel = true;
        long nowTunnel = System.currentTimeMillis();
        if (!"GPS 터널 DR · 0기".equals(formatGpsChipText(stSat, nowTunnel + 50L))
                || !formatGpsDetailText(stSat, nowTunnel + 50L).startsWith("터널 DR(0/12기) · ")) {
            throw new AssertionError("Tunnel DR sat format mismatch: " + formatGpsDetailText(stSat, nowTunnel + 50L));
        }
        binder.onSvStatusChanged(5, new int[5], new float[]{22.0f}, new float[5], new float[5], 0, 0, 0, 0);
        stSat.lastGpsFixMs = System.currentTimeMillis() - 5000L;
        long nowWaitSat = System.currentTimeMillis();
        if (!"GPS 대기 · 0/5기".equals(formatGpsChipText(stSat, nowWaitSat))
                || !"수신 대기 중 (관측 5기)".equals(formatGpsDetailText(stSat, nowWaitSat))) {
            throw new AssertionError("Waiting sat format mismatch: " + formatGpsDetailText(stSat, nowWaitSat));
        }

        NavState stNmea = new NavState();
        long tNmea = 500000L;
        binder.onNmeaReceived(0L, "$GNGGA,092725.00,3638.1486,N,12729.3712,E,1,09,0.9,52.3,M,18.0,M,,*48");
        if (verifyNmeaChecksum("$GNGGA,092725.00,3638.1486,N,12729.3712,E,1,09,0.9,52.3,M,18.0,M,,*48")) {
            throw new AssertionError("Bad NMEA checksum must fail verification");
        }
        parseNmeaSentence(stNmea, "$GNGGA,092725.00,3638.1486,N,12729.3712,E,1,09,0.9,52.3,M,18.0,M,,*49", tNmea, null);
        parseNmeaSentence(stNmea, "$GNRMC,092725.00,A,3638.1486,N,12729.3712,E,12.5,83.4,161126,,,A*4C", tNmea + 10L, null);
        if (stNmea.gpsSatUsed != 9 || Math.abs(stNmea.lat - 36.63581) > 0.0001
                || Math.abs(stNmea.lon - 127.48952) > 0.0001 || stNmea.gpsFixStatus != 3) {
            throw new AssertionError("NMEA GGA/RMC parse mismatch: lat=" + stNmea.lat + " sat=" + stNmea.gpsSatUsed);
        }

        if (parseAndroidDurationMs("+1h23m45s678ms") != 5025678L || parseAndroidDurationMs("+45s10ms") != 45010L) {
            throw new AssertionError("Android duration parser mismatch");
        }
        String sampleLocDump = "Current Location Manager state:\n"
                + "  Last Known Locations:\n"
                + "    gps: Location[gps 36.635810,127.489520 acc=5 et=+1h23m45s678ms vel=12.50 bear=83.0 odoS=1 gyroS=0 gpsstatus=3 drstatus=0 Bundle[{DREHPE=4.2, satellites=11}]]\n"
                + "  Last Known Locations Coarse:\n"
                + "    gps: Location[gps 37.000000,128.000000 acc=2000 et=+1h23m45s678ms Bundle[{satellites=99}]]\n";
        NavState stDump = new NavState();
        testServiceDumps("TBT Trap Info:\n" + sampleDump + "SCC HU P Info:\n  OffRouteStatus = 7\n", sampleLocDump);
        long tDump = 800000L;
        if (!parseDumpsysLocation(sampleLocDump, stDump, (5025678L + 1000L) * 1000000L, tDump, null)
                || stDump.gpsSatUsed != 11 || Math.abs(stDump.lat - 36.63581) > 0.0001) {
            throw new AssertionError("dumpsys location fresh parse mismatch: sat=" + stDump.gpsSatUsed + " lat=" + stDump.lat);
        }
        NavState stDumpStale = new NavState();
        if (parseDumpsysLocation(sampleLocDump, stDumpStale, (5025678L + 30000L) * 1000000L, tDump, null)) {
            throw new AssertionError("dumpsys location stale sample (>20s) must be rejected");
        }

        if (!DUMP_DIR_PATH.startsWith("/dev/hkg_tmp/")
                || !STATUS_FILE_PATH.startsWith("/dev/hkg_tmp/")
                || !SHOW_UI_TRIGGER_PATH.startsWith("/dev/hkg_tmp/")
                || !CHECK_UPDATE_TRIGGER_PATH.startsWith("/dev/hkg_tmp/")
                || !OTA_RESTART_FLAG_PATH.startsWith("/dev/hkg_tmp/")
                || !SVC_PID_FILE_PATH.startsWith("/dev/hkg_tmp/")
                || !JAVA_PID_FILE_PATH.startsWith("/dev/hkg_tmp/")
                || !HOTSPOT_PAUSE_FILE_PATH.startsWith("/dev/hkg_tmp/")
                || !PANEL_TMP_ZIP_PATH.startsWith("/dev/hkg_tmp/")) {
            throw new AssertionError("All volatile runtime paths must live under /dev/hkg_tmp/");
        }
        if (TRACE_MAX_BYTES < 256L * 1024L || TRACE_MAX_BYTES > 512L * 1024L) {
            throw new AssertionError("TRACE_MAX_BYTES out of 256~512 KB range: " + TRACE_MAX_BYTES);
        }
        setProcessArgV0(PROCESS_ARGV0);

        File testTmpRoot = new File(System.getProperty("java.io.tmpdir"),
                "carrotbridge_ramdisk_test_" + System.nanoTime());
        testTmpRoot.mkdirs();
        try {
            File noSyncFile = new File(testTmpRoot, "status.json");
            byte[] sampleBytes = "{\"ok\":true}\n".getBytes(UTF8);
            writeBytesNoSync(noSyncFile, sampleBytes);
            File leftoverTmp = new File(noSyncFile.getAbsolutePath() + ".tmp");
            if (!noSyncFile.isFile() || noSyncFile.length() != sampleBytes.length || leftoverTmp.exists()) {
                throw new AssertionError("writeBytesNoSync verification failed");
            }

            File testTrace = new File(testTmpRoot, "tbt_live_trace.log");
            NavState traceState = new NavState();
            String subInfo = "I/Java_Layer: [Cluster] [IL TBT Sub Info - 0x4D] Distance To Destination = 2.3km";
            parseLogcatLine("I/Java_Layer: [Cluster] [POSInfo] RangeSpeed = 95", traceState, testTrace, 60000L);
            if (testTrace.exists() || traceState.stdPosRangeAvgSpeed != 95) {
                throw new AssertionError("Idle logging must not suppress navigation updates");
            }
            parseLogcatLine(subInfo, traceState, testTrace, 61000L);
            long traceBytes = testTrace.length();
            parseLogcatLine(subInfo, traceState, testTrace, 62000L);
            parseLogcatLine("I/Java_Layer: [Cluster] [POSInfo] Size : 8", traceState, testTrace, 63000L);
            if (traceBytes == 0L || traceBytes != testTrace.length() || traceState.lastLogcatSubInfoMs != 62000L
                    || needsClusterWake(63000L, 1000L, traceState.lastMnsoftLogMs)
                    || !needsClusterWake(67500L, 1000L, traceState.lastMnsoftLogMs)
                    || needsClusterWake(68500L, 67500L, traceState.lastMnsoftLogMs)) {
                throw new AssertionError("Duplicate filtering or MNsoft logger wake timing failed");
            }
            traceState.fullTrace = true;
            parseLogcatLine(subInfo, traceState, testTrace, 64000L);
            if (testTrace.length() <= traceBytes || !traceSampleDue(true, 64000L, 63000L)
                    || traceSampleDue(false, 64000L, 63000L) || !traceSampleDue(false, 73000L, 63000L)) {
                throw new AssertionError("Detailed trace override or sample interval failed");
            }
            FileOutputStream padFos = new FileOutputStream(testTrace);
            try {
                byte[] chunk = new byte[4096];
                long remaining = TRACE_MAX_BYTES;
                while (remaining > 0L) {
                    int n = (int) Math.min(chunk.length, remaining);
                    padFos.write(chunk, 0, n);
                    remaining -= n;
                }
            } finally {
                padFos.close();
            }
            appendTraceLine(testTrace, "ROTATE_CHECK");
            File oldTrace = new File(testTrace.getAbsolutePath() + ".old");
            if (!oldTrace.isFile() || oldTrace.length() != TRACE_MAX_BYTES
                    || !testTrace.isFile() || testTrace.length() >= 256L) {
                throw new AssertionError("Trace rotation test failed: cur=" + testTrace.length() + " old=" + oldTrace.length());
            }
            String curLine = new String(readAllBytes(new FileInputStream(testTrace)), UTF8);
            if (!curLine.contains("ROTATE_CHECK")) {
                throw new AssertionError("Rotated trace missing new log line");
            }
        } finally {
            File[] children = testTmpRoot.listFiles();
            if (children != null) {
                for (File child : children) {
                    child.delete();
                }
            }
            testTmpRoot.delete();
        }

        // PanelSnapshot + status JSON tests for HMG-API split-screen widget
        NavState stPanel3d = new NavState();
        applySvStatus(stPanel3d, 13, new float[]{32.5f, 41.0f, 28.0f}, 0x1F, 0x0F, nowV2);
        stPanel3d.lat = 36.63581;
        stPanel3d.lon = 127.48952;
        stPanel3d.headingDeg = 83.0;
        stPanel3d.lastGpsFixMs = nowV2;
        stPanel3d.gpsFixStatus = 3;
        PanelSnapshot p3d = buildPanelSnapshot(
                stPanel3d, nowV2 + 50L, true, "192.168.0.103", nowV2, 55.4, 342,
                "192.168.0.1", true, 2, false);
        if (p3d.commaTone != 0 || !"연결됨".equals(p3d.commaValue)
                || !"192.168.0.103 · 55 km/h · 경로 342pt".equals(p3d.commaSub)
                || p3d.gpsTone != 0 || !"위성 3D · 9기".equals(p3d.gpsValue) || p3d.gpsMeterPct != 69
                || !"hotspot".equals(p3d.radioIcon) || !"핫스팟(AP)".equals(p3d.radioValue)
                || !"192.168.0.1 · 접속 기기 2대".equals(p3d.radioSub)) {
            throw new AssertionError("PanelSnapshot 3D mismatch: " + p3d.signature());
        }
        PanelSnapshot pTunnel = buildPanelSnapshot(
                stV2, nowV2 + 50L, false, "", 0L, 0.0, 0,
                "", false, 0, false);
        if (pTunnel.commaTone != 3 || !"전송 꺼짐".equals(pTunnel.commaValue)
                || pTunnel.gpsTone != 1 || !"터널 DR · 0기".equals(pTunnel.gpsValue)
                || !"꺼짐".equals(pTunnel.radioValue) || !"무선 연결 없음".equals(pTunnel.radioSub)) {
            throw new AssertionError("PanelSnapshot tunnel/off mismatch: " + pTunnel.signature());
        }
        String statusJsonStr = buildStatusJsonString(stPanel3d, pkt.toJson(), new LinkedHashSet<String>(), p3d);
        List<WlanNetInfo> nets = Collections.singletonList(new WlanNetInfo("192.168.0.1", "192.168.0.255"));
        WlanSnapshot emptyTable = new WlanSnapshot(nowV2, nets, Collections.<String>emptySet());
        if (!emptyTable.fresh(nowV2 + 3499L) || emptyTable.fresh(nowV2 + 3500L)
                || emptyTable.fresh(nowV2 - 1L) || new WlanSnapshot(nowV2, nets, null).fresh(nowV2)
                || new WlanSnapshot(nowV2, Collections.<WlanNetInfo>emptyList(), emptyTable.peers).fresh(nowV2)
                || statusJsonStr.contains("\"arpScanMs\"") || !statusJsonStr.contains("\"udp7705Ready\": false")
                || !statusJsonStr.contains("\"lastPacket\": " + pkt.toJson())
                || pkt.toJson().contains("arpScanMs") || pkt.toJson().contains("udp7705Ready")) {
            throw new AssertionError("Network snapshot freshness or UDP / status separation failed");
        }
        if (!statusJsonStr.contains("\"commaValue\": \"연결됨\"")
                || !statusJsonStr.contains("\"gpsTileValue\": \"위성 3D · 9기\"")
                || !statusJsonStr.contains("\"gpsMeterPct\": 69")
                || !statusJsonStr.contains("\"radioValue\": \"핫스팟(AP)\"")
                || !statusJsonStr.contains("\"lastPacket\":")) {
            throw new AssertionError("Status JSON missing panel fields: " + statusJsonStr);
        }

        // HMG-API panel OTA sync logic tests
        String sampleShaHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        if (!sampleShaHex.equals(parseSha256Text(sampleShaHex.toUpperCase(Locale.US) + "  carrotbridge-panel.zip\n"))
                || !"".equals(parseSha256Text("not-a-sha256"))
                || !"".equals(parseSha256Text(""))) {
            throw new AssertionError("parseSha256Text mismatch");
        }
        if (compareSemver("1.0.1", "1.0.0") <= 0
                || compareSemver("1.10.0", "1.2.0") <= 0
                || compareSemver("1.0.0", "1.0.0") != 0
                || compareSemver("1.0.0", "1.1.0") >= 0) {
            throw new AssertionError("compareSemver mismatch");
        }
        if (needsHmgApiPanelSync(false, false, false, "1.0.0", "")
                || needsHmgApiPanelSync(false, false, true, "1.0.0", "")
                || !needsHmgApiPanelSync(true, false, false, "1.0.0", "")
                || needsHmgApiPanelSync(true, true, false, "1.0.0", "1.0.0")
                || !needsHmgApiPanelSync(true, true, true, "1.0.0", "1.0.0")
                || !needsHmgApiPanelSync(true, true, false, "1.0.1", "1.0.0")
                || needsHmgApiPanelSync(true, true, false, "1.0.0", "1.1.0")
                || !needsHmgApiPanelSync(true, true, false, "1.0.0", "")) {
            throw new AssertionError("needsHmgApiPanelSync decision matrix mismatch");
        }
        String sampleVerJson = "{\n"
                + "  \"version\": \"1.3.6\",\n"
                + "  \"release_panel_version\": \"1.0.0\",\n"
                + "  \"release_panel_zip_url\": \"https://github.com/GRT47/HKG_5W_CarrotNavi/releases/latest/download/carrotbridge-panel.zip\",\n"
                + "  \"release_panel_zip_sha256_url\": \"https://github.com/GRT47/HKG_5W_CarrotNavi/releases/latest/download/carrotbridge-panel.zip.sha256\"\n"
                + "}\n";
        if (!"1.0.0".equals(extractJsonString(sampleVerJson, "release_panel_version"))
                || !"https://github.com/GRT47/HKG_5W_CarrotNavi/releases/latest/download/carrotbridge-panel.zip"
                        .equals(extractJsonString(sampleVerJson, "release_panel_zip_url"))
                || !"https://github.com/GRT47/HKG_5W_CarrotNavi/releases/latest/download/carrotbridge-panel.zip.sha256"
                        .equals(extractJsonString(sampleVerJson, "release_panel_zip_sha256_url"))) {
            throw new AssertionError("extractJsonString failed for release_panel_* fields");
        }

        // 7. Speed bump distance countdown & stale-camera clearing tests
        // 7a. Live Gen5W speed bump countdown (must not clamp to 60m or jump back up when live dist clears)
        NavState stBumpLive = new NavState();
        stBumpLive.roadcate = 1;
        stBumpLive.posSpeedKph = 36.0; // 10 m/s
        long tBump0 = 2_000_000_000_000L;
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 8 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stBumpLive, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 100 warnDistUnderDec: 0 warnDistScale: 0", stBumpLive, null);
        CarrotPacket bpLive1 = buildCarrotPacket(stBumpLive, tBump0);
        if (bpLive1.nSdiType != 22 || bpLive1.nSdiDist != 100 || bpLive1.nSdiPlusDist != 100 || bpLive1.roadcate != 4) {
            throw new AssertionError("Speed bump 100m initial mismatch: " + bpLive1.toJson());
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 40 warnDistUnderDec: 0 warnDistScale: 0", stBumpLive, null);
        CarrotPacket bpLive2 = buildCarrotPacket(stBumpLive, tBump0 + 6000L);
        if (bpLive2.nSdiDist != 40 || bpLive2.nSdiPlusDist != 40) {
            throw new AssertionError("Speed bump must not clamp 40m up to 60m: " + bpLive2.toJson());
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 10 warnDistUnderDec: 0 warnDistScale: 0", stBumpLive, null);
        CarrotPacket bpLive3 = buildCarrotPacket(stBumpLive, tBump0 + 9000L);
        if (bpLive3.nSdiDist != 10) {
            throw new AssertionError("Speed bump 10m mismatch: " + bpLive3.toJson());
        }
        CarrotPacket bpLive4 = buildCarrotPacket(stBumpLive, tBump0 + 9400L);
        if (bpLive4.nSdiDist != BUMP_HOLD_DIST_M) {
            throw new AssertionError("Speed bump sub-step should settle at hold floor " + BUMP_HOLD_DIST_M + ": " + bpLive4.toJson());
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 65535 warnDistUnderDec: 15 warnDistScale: 15", stBumpLive, null);
        CarrotPacket bpLive5 = buildCarrotPacket(stBumpLive, tBump0 + 9800L);
        if (bpLive5.nSdiDist != BUMP_HOLD_DIST_M) {
            throw new AssertionError("Speed bump must hold floor when live dist clears while warningZone=8: " + bpLive5.toJson());
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stBumpLive, null);
        CarrotPacket bpLiveClear = buildCarrotPacket(stBumpLive, tBump0 + 10200L);
        if (bpLiveClear.nSdiType != -1 || stBumpLive.bumpActive) {
            throw new AssertionError("Speed bump clear failed: " + bpLiveClear.toJson());
        }

        // 7b. No-live-distance fallback & SCC nextCamDist isolation + stationary behavior
        NavState stBumpFallback = new NavState();
        stBumpFallback.posSpeedKph = 36.0; // 10 m/s
        stBumpFallback.nextCamDist = 350;  // SCC forward camera dist must not pollute speed bump dist
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 8 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stBumpFallback, null);
        CarrotPacket bpFb0 = buildCarrotPacket(stBumpFallback, tBump0);
        if (bpFb0.nSdiDist != 40 || bpFb0.nSdiPlusDist != 40) {
            throw new AssertionError("Fallback speed bump must start at 40m (without nextCamDist): " + bpFb0.toJson());
        }
        CarrotPacket bpFb1 = buildCarrotPacket(stBumpFallback, tBump0 + 1000L);
        CarrotPacket bpFb2 = buildCarrotPacket(stBumpFallback, tBump0 + 2000L);
        CarrotPacket bpFb4 = buildCarrotPacket(stBumpFallback, tBump0 + 4000L);
        if (bpFb1.nSdiDist != 30 || bpFb2.nSdiDist != 20 || bpFb4.nSdiDist != BUMP_HOLD_DIST_M) {
            throw new AssertionError("Fallback speed bump countdown mismatch: 1s=" + bpFb1.nSdiDist + " 2s=" + bpFb2.nSdiDist + " 4s=" + bpFb4.nSdiDist);
        }
        NavState stBumpParked = new NavState();
        stBumpParked.posSpeedKph = 0.0;
        stBumpParked.warningZone = 8;
        CarrotPacket bpPark1 = buildCarrotPacket(stBumpParked, tBump0);
        CarrotPacket bpPark2 = buildCarrotPacket(stBumpParked, tBump0 + 2000L);
        if (bpPark1.nSdiDist != 40 || bpPark2.nSdiDist != 40) {
            throw new AssertionError("Parked fallback bump must stay at 40m: " + bpPark1.nSdiDist + " -> " + bpPark2.nSdiDist);
        }

        // 7c. Camera-to-bump transition clears stale camera warnDistM
        NavState stCamToBump = new NavState();
        stCamToBump.posSpeedKph = 36.0;
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 0 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 60 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", stCamToBump, null);
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateNaviWarnDist() warnDistOverDec: 240 warnDistUnderDec: 0 warnDistScale: 0", stCamToBump, null);
        CarrotPacket bpCamPre = buildCarrotPacket(stCamToBump, tBump0);
        if (bpCamPre.nSdiType != 1 || bpCamPre.nSdiDist != 240) {
            throw new AssertionError("Pre-bump camera mismatch: " + bpCamPre.toJson());
        }
        parseLogcatLine("D/ClusterService(  555): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 8 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 3 speedLimitUnit: 3 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert0", stCamToBump, null);
        CarrotPacket bpAfterCam = buildCarrotPacket(stCamToBump, tBump0 + 200L);
        if (stCamToBump.camWarnDistM != 0 || bpAfterCam.nSdiType != 22 || bpAfterCam.nSdiDist != 40) {
            throw new AssertionError("Stale camera distance leaked into speed bump: camWarnDistM=" + stCamToBump.camWarnDistM + " pkt=" + bpAfterCam.toJson());
        }

        // 7d. Signed/unsigned warningZone codes (-128, 128, 15) all map to speed bump
        int[] bumpCodes = new int[]{-128, 128, 15};
        for (int code : bumpCodes) {
            NavState stCode = new NavState();
            stCode.warningZone = code;
            CarrotPacket bpCode = buildCarrotPacket(stCode, tBump0);
            if (bpCode.nSdiType != 22) {
                throw new AssertionError("warningZone=" + code + " failed to map to speed bump: " + bpCode.toJson());
            }
        }

        // 7e. Legacy fixedSpeed with live 30m dist must not clamp up to 50m
        NavState stLegacyNear = new NavState();
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateTBTTrapInfo() fixedSpeed: 60 mobileSpeed: 0 overSpeedAlarm: 1 redlineSpeed: 0 nonSpeed: 0 warningZone: 0 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 60 busSpeed: 0 speedLimitType: 1 speedLimitUnit: 1 speedInfoType: 1 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert1", stLegacyNear, null);
        parseLogcatLine("D/ClusterService(  612): NaviCluster.updateNaviWarnDist() overDec: 30 underDec: 0 scale: 0", stLegacyNear, null);
        CarrotPacket bpLegacyNear = buildCarrotPacket(stLegacyNear, tBump0);
        if (bpLegacyNear.nSdiType != 1 || bpLegacyNear.nSdiDist != 30) {
            throw new AssertionError("Legacy camera 30m must not clamp up to 50m: " + bpLegacyNear.toJson());
        }

        // 8. OTA Update Popup notes parsing, serialization, detection, and countdown tests
        String escapedSampleJson = "{\"version\":\"1.3.7\",\"release_panel_version\":\"1.2.1\","
                + "\"release_notes\":\"[새 기능]\\n• \\\"자동 업데이트\\\" 팝업 추가\\\\OK\\n  - 20초 자동 닫힘\\n\\u0041B\"}";
        String unescapedNotes = extractJsonStringUnescaped(escapedSampleJson, "release_notes");
        if (!unescapedNotes.contains("\"자동 업데이트\" 팝업 추가\\OK")
                || !unescapedNotes.contains("\n  - 20초 자동 닫힘\nAB")) {
            throw new AssertionError("extractJsonStringUnescaped mismatch: " + unescapedNotes);
        }

        String sampleChangelogMd = "# HKG 5W CarrotNavi Bridge 1.3.7\n\n"
                + "## :sparkles: 새 기능\n"
                + "- **업데이트 팝업** 추가\n"
                + "  - `20초` 자동 닫힘\n\n"
                + "## :lady_beetle: 수정된 문제\n"
                + "- **방지턱 감속** 목표 속도 수정\n";
        String formattedNotes = formatMarkdownChangelogForPopup(sampleChangelogMd);
        if (!"[새 기능]\n• 업데이트 팝업 추가\n  - 20초 자동 닫힘\n[수정된 문제]\n• 방지턱 감속 목표 속도 수정".equals(formattedNotes)) {
            throw new AssertionError("formatMarkdownChangelogForPopup mismatch: " + formattedNotes);
        }

        UpdatePopupInfo origPopup = new UpdatePopupInfo(
                "자동 업데이트 완료",
                "v1.3.6 → v1.3.7",
                "새 버전이 자동으로 적용되어 브릿지가 재시작되었습니다.",
                formattedNotes
        );
        UpdatePopupInfo parsedPopup = parseUpdatePopup(serializeUpdatePopup(origPopup));
        if (parsedPopup == null
                || !origPopup.title.equals(parsedPopup.title)
                || !origPopup.versionBadge.equals(parsedPopup.versionBadge)
                || !origPopup.subtitle.equals(parsedPopup.subtitle)
                || !origPopup.notes.equals(parsedPopup.notes)) {
            throw new AssertionError("UpdatePopup round-trip mismatch");
        }

        if (!isRecentOtaStatusForVersion("새 버전(v1.3.7) 업데이트 완료 (10:20:00)", 15000L, "1.3.7")
                || isRecentOtaStatusForVersion("새 버전(v1.3.7) 업데이트 완료 (10:20:00)", 181000L, "1.3.7")
                || isRecentOtaStatusForVersion("새 버전(v1.3.6) 업데이트 완료 (10:20:00)", 15000L, "1.3.7")
                || isRecentOtaStatusForVersion("최신 버전 유지 중 (v1.3.7, 내비ON 확인: 10:20:00)", 15000L, "1.3.7")) {
            throw new AssertionError("isRecentOtaStatusForVersion matrix mismatch");
        }

        UpdatePopupInfo bridgeFromJson = buildPopupInfoFromVersionJson(
                escapedSampleJson, "1.3.6", "1.3.7", true, false, "");
        if (!"자동 업데이트 완료".equals(bridgeFromJson.title)
                || !"v1.3.6 → v1.3.7".equals(bridgeFromJson.versionBadge)
                || !bridgeFromJson.notes.contains("자동 업데이트")) {
            throw new AssertionError("buildPopupInfoFromVersionJson bridge mismatch");
        }
        UpdatePopupInfo panelFromJson = buildPopupInfoFromVersionJson(
                "{\"version\":\"1.3.7\",\"release_panel_version\":\"1.2.1\"}", "1.3.7", "1.3.7", false, true, "");
        if (!"분할화면 패널 업데이트".equals(panelFromJson.title)
                || !"패널 v1.2.1".equals(panelFromJson.versionBadge)
                || !panelFromJson.notes.contains("분할화면 패널")) {
            throw new AssertionError("buildPopupInfoFromVersionJson panel fallback mismatch");
        }
        UpdatePopupInfo fallbackFromEmpty = buildPopupInfoFromVersionJson(
                "{\"version\":\"1.3.7\"}", "1.3.6", "1.3.7", true, false, "");
        if (!fallbackFromEmpty.notes.contains("v1.3.7")) {
            throw new AssertionError("buildPopupInfoFromVersionJson empty fallback mismatch");
        }

        if (!"20초 후 닫힘".equals(StatusDashboardOverlay.formatUpdatePopupCountdownText(1000L, false, 20000L, 1000L))
                || !"15초 후 닫힘".equals(StatusDashboardOverlay.formatUpdatePopupCountdownText(1000L, false, 20000L, 6000L))
                || !"12초 · 일시정지".equals(StatusDashboardOverlay.formatUpdatePopupCountdownText(1000L, true, 12000L, 99999L))
                || StatusDashboardOverlay.shouldAutoCloseUpdatePopup(1000L, true, 99999L)
                || StatusDashboardOverlay.shouldAutoCloseUpdatePopup(1000L, false, 20999L)
                || !StatusDashboardOverlay.shouldAutoCloseUpdatePopup(1000L, false, 21000L)) {
            throw new AssertionError("UpdatePopup countdown helper mismatch");
        }

        // 9. Test section average speed smart release (v1.3.8)
        setSectionAvgControlEnabled(false);
        NavState stSecCtrl = new NavState();
        stSecCtrl.nRoadLimitSpeed = 100;
        stSecCtrl.roadcate = 1;
        stSecCtrl.rangeCamInfo = 1;
        stSecCtrl.rangeCamSpdLimit = 100;
        stSecCtrl.rangeCamDist = 3000;
        stSecCtrl.rangeCamAvgMovingSpd = 85;
        long tSec = 100000L;
        CarrotPacket pSecOff = buildCarrotPacket(stSecCtrl, tSec);
        if (pSecOff.nSdiType != 4 || pSecOff.nSdiBlockType != 2 || pSecOff.uiSectionReleased || pSecOff.nSdiBlockAverageSpeed != 85) {
            throw new AssertionError("Section avg control OFF must keep flat section limit");
        }

        setSectionAvgControlEnabled(true);
        // 9b. Approaching section start camera must stay locked and not integrate distance/time
        stSecCtrl.speedInfoType = 4;
        stSecCtrl.cameraSafetyAlert = 4;
        stSecCtrl.rangeCamDist = 300;
        CarrotPacket pSecStart = buildCarrotPacket(stSecCtrl, tSec + 1000L);
        if (pSecStart.nSdiType != 4 || pSecStart.nSdiBlockType != 2 || pSecStart.uiSectionReleased || stSecCtrl.sectionInsideActive) {
            throw new AssertionError("Section start approach must lock flat limit");
        }

        // 9c. Inside section: hysteresis release (<= limit-3), hold (limit-2), re-engage (>= limit-1)
        stSecCtrl.speedInfoType = 0;
        stSecCtrl.cameraSafetyAlert = 0;
        stSecCtrl.rangeCamDist = 2500;
        stSecCtrl.rangeCamAvgMovingSpd = 98;
        CarrotPacket pSecNotYet = buildCarrotPacket(stSecCtrl, tSec + 2000L);
        if (pSecNotYet.nSdiType != 4 || pSecNotYet.nSdiBlockType != 2 || pSecNotYet.uiSectionReleased) {
            throw new AssertionError("avg=98 (limit 100) must not release before -3 kph margin");
        }
        stSecCtrl.rangeCamAvgMovingSpd = 97;
        CarrotPacket pSecRel = buildCarrotPacket(stSecCtrl, tSec + 3000L);
        if (pSecRel.nSdiType != 3 || pSecRel.nSdiBlockType != -1 || pSecRel.nSdiSpeedLimit != 100
                || pSecRel.nSdiDist != 2500 || !pSecRel.uiSectionReleased || pSecRel.uiSectionAvgEstimated) {
            throw new AssertionError("avg=97 (limit 100) must release flat limit with nSdiType=3");
        }
        stSecCtrl.rangeCamAvgMovingSpd = 98;
        CarrotPacket pSecHold = buildCarrotPacket(stSecCtrl, tSec + 4000L);
        if (pSecHold.nSdiType != 3 || pSecHold.nSdiBlockType != -1 || !pSecHold.uiSectionReleased) {
            throw new AssertionError("Hysteresis must keep released state at avg=98");
        }
        stSecCtrl.rangeCamAvgMovingSpd = 99;
        CarrotPacket pSecReengage = buildCarrotPacket(stSecCtrl, tSec + 5000L);
        if (pSecReengage.nSdiType != 4 || pSecReengage.nSdiBlockType != 2 || pSecReengage.uiSectionReleased) {
            throw new AssertionError("avg=99 (>= limit-1) must re-engage flat section limit");
        }

        // 9d. Approaching end camera keeps nSdiType=3 + real remaining dist so CarrotPilot decelerates smoothly
        stSecCtrl.rangeCamAvgMovingSpd = 90;
        stSecCtrl.rangeCamDist = 220;
        stSecCtrl.speedInfoType = 1;
        stSecCtrl.cameraSafetyAlert = 1;
        stSecCtrl.camWarnDistM = 220;
        CarrotPacket pSecEnd = buildCarrotPacket(stSecCtrl, tSec + 6000L);
        if (pSecEnd.nSdiType != 3 || pSecEnd.nSdiBlockType != -1 || pSecEnd.nSdiDist != 220 || !pSecEnd.uiSectionReleased) {
            throw new AssertionError("Section end approach mismatch: dist=" + pSecEnd.nSdiDist);
        }

        // 9e. Unknown distance failsafe lock
        stSecCtrl.speedInfoType = 0;
        stSecCtrl.cameraSafetyAlert = 0;
        stSecCtrl.rangeCamDist = 0;
        stSecCtrl.camPopupDistM = 0;
        stSecCtrl.camWarnDistM = 0;
        stSecCtrl.nextCamDist = 0;
        stSecCtrl.rangeCamAvgMovingSpd = 80;
        CarrotPacket pSecNoDist = buildCarrotPacket(stSecCtrl, tSec + 7000L);
        if (pSecNoDist.nSdiType != 4 || pSecNoDist.nSdiBlockType != 2 || pSecNoDist.nSdiDist != 500 || pSecNoDist.uiSectionReleased) {
            throw new AssertionError("Unknown section distance must lock flat limit");
        }

        // 9g. Clear section resets tracker
        stSecCtrl.rangeCamInfo = 0;
        stSecCtrl.rangeCamSpdLimit = 0;
        stSecCtrl.rangeCamAvgMovingSpd = 0;
        CarrotPacket pSecCleared = buildCarrotPacket(stSecCtrl, tSec + 8000L);
        if (stSecCtrl.sectionInsideActive || stSecCtrl.sectionAvgReleased || stSecCtrl.sectionAvgIsEstimated
                || stSecCtrl.sectionIntegrTimeSec != 0.0 || stSecCtrl.sectionIntegrDistM != 0.0
                || pSecCleared.nSdiBlockType != -1) {
            throw new AssertionError("Section tracker did not reset on section clear");
        }

        // 9f. Self-calculated fallback + stationary guard
        NavState stSecCalc = new NavState();
        stSecCalc.nRoadLimitSpeed = 100;
        stSecCalc.roadcate = 1;
        stSecCalc.rangeCamInfo = 1;
        stSecCalc.rangeCamSpdLimit = 100;
        stSecCalc.rangeCamDist = 1800;
        stSecCalc.posSpeedKph = 0.0;
        for (int i = 0; i <= 3; i++) {
            CarrotPacket pStop = buildCarrotPacket(stSecCalc, 200000L + (i * 2000L));
            if (pStop.nSdiType != 4 || pStop.nSdiBlockType != 2 || pStop.uiSectionReleased || pStop.nSdiBlockAverageSpeed != 0) {
                throw new AssertionError("Stationary vehicle must never trigger self-calc release");
            }
        }
        NavState stSecMove = new NavState();
        stSecMove.nRoadLimitSpeed = 100;
        stSecMove.roadcate = 1;
        stSecMove.rangeCamInfo = 1;
        stSecMove.rangeCamSpdLimit = 100;
        stSecMove.rangeCamDist = 1800;
        stSecMove.posSpeedKph = 90.0;
        CarrotPacket pMove = null;
        for (int i = 0; i <= 6; i++) {
            pMove = buildCarrotPacket(stSecMove, 300000L + (i * 1000L));
        }
        if (pMove == null || pMove.nSdiBlockAverageSpeed != 90 || !pMove.uiSectionAvgEstimated
                || pMove.nSdiType != 3 || pMove.nSdiBlockType != -1 || !pMove.uiSectionReleased) {
            throw new AssertionError("Self-calc fallback failed: avg=" + (pMove != null ? pMove.nSdiBlockAverageSpeed : -1));
        }
        setSectionAvgControlEnabled(false);

        // 10. Test USB Wi-Fi (rtwlan0 / rtwlan1 / wlan1) multi-interface support (v1.3.9)
        if (!isSupportedWlanIfaceName("wlan0")
                || !isSupportedWlanIfaceName("rtwlan0")
                || !isSupportedWlanIfaceName("rtwlan1")
                || !isSupportedWlanIfaceName("wlan1")
                || isSupportedWlanIfaceName("rmnet0")
                || isSupportedWlanIfaceName("eth0")
                || isSupportedWlanIfaceName("lo")
                || isSupportedWlanIfaceName("p2p0")) {
            throw new AssertionError("isSupportedWlanIfaceName mismatch");
        }
        if (isUsbWlanIfaceName("wlan0")
                || !isUsbWlanIfaceName("rtwlan0")
                || !isUsbWlanIfaceName("rtwlan1")
                || !isUsbWlanIfaceName("wlan1")) {
            throw new AssertionError("isUsbWlanIfaceName mismatch");
        }

        List<WlanNetInfo> singleRtwlan1 = Collections.singletonList(
                new WlanNetInfo("rtwlan1", "10.100.10.101", "10.100.10.255"));
        WlanNetInfo selSingle = selectPrimaryWlanNetInfo(singleRtwlan1, "");
        if (!"rtwlan1".equals(selSingle.ifaceName)
                || !"10.100.10.101".equals(selSingle.localIp)
                || !"10.100.10.255".equals(selSingle.broadcastIp)) {
            throw new AssertionError("selectPrimaryWlanNetInfo single rtwlan1 mismatch");
        }

        List<WlanNetInfo> dualWlans = Arrays.asList(
                new WlanNetInfo("wlan0", "192.168.0.1", "192.168.0.255"),
                new WlanNetInfo("rtwlan1", "10.100.10.101", "10.100.10.255"));
        if (!"wlan0".equals(selectPrimaryWlanNetInfo(dualWlans, "").ifaceName)
                || !"rtwlan1".equals(selectPrimaryWlanNetInfo(dualWlans, "10.100.10.200").ifaceName)
                || !"wlan0".equals(selectPrimaryWlanNetInfo(dualWlans, "192.168.0.103").ifaceName)) {
            throw new AssertionError("selectPrimaryWlanNetInfo peer affinity mismatch");
        }
        WlanNetInfo emptyFallback = selectPrimaryWlanNetInfo(Collections.<WlanNetInfo>emptyList(), "");
        if (!"wlan0".equals(emptyFallback.ifaceName) || !"".equals(emptyFallback.localIp)
                || !"192.168.0.255".equals(emptyFallback.broadcastIp)) {
            throw new AssertionError("selectPrimaryWlanNetInfo empty fallback mismatch");
        }

        if (isValidRemotePeerIp("10.100.10.101", dualWlans)
                || isValidRemotePeerIp("10.100.10.255", dualWlans)
                || isValidRemotePeerIp("192.168.0.1", dualWlans)
                || isValidRemotePeerIp("127.0.0.1", dualWlans)
                || !isValidRemotePeerIp("10.100.10.200", dualWlans)
                || !isValidRemotePeerIp("192.168.0.103", dualWlans)) {
            throw new AssertionError("isValidRemotePeerIp multi-iface mismatch");
        }

        List<String> arpSample = Arrays.asList(
                "IP address       HW type     Flags       HW address            Mask     Device",
                "192.168.0.103    0x1         0x2         aa:bb:cc:dd:ee:01     *        wlan0",
                "192.168.43.50    0x1         0x2         aa:bb:cc:dd:ee:02     *        rtwlan0",
                "10.100.10.200    0x1         0x2         aa:bb:cc:dd:ee:03     *        rtwlan1",
                "10.100.10.201    0x1         0x0         00:00:00:00:00:00     *        rtwlan1",
                "10.100.10.101    0x1         0x2         aa:bb:cc:dd:ee:04     *        rtwlan1",
                "10.58.184.218    0x1         0x2         aa:bb:cc:dd:ee:05     *        rmnet0",
                "192.168.0.123    0x1         0x2         aa:bb:cc:dd:ee:06     *        eth0");
        Set<String> parsedArp = parseWlanArpPeers(arpSample, dualWlans);
        if (parseWlanArpPeers(Arrays.asList(arpSample.get(0), "truncated"), dualWlans) != null
                || parseWlanArpPeers(Collections.<String>emptyList(), dualWlans) != null
                || !parseWlanArpPeers(Collections.singletonList(arpSample.get(0)), dualWlans).isEmpty()) {
            throw new AssertionError("Failed and empty ARP scans must be distinct");
        }
        if (parsedArp.size() != 3
                || !parsedArp.contains("192.168.0.103")
                || !parsedArp.contains("192.168.43.50")
                || !parsedArp.contains("10.100.10.200")
                || parsedArp.contains("10.100.10.201")
                || parsedArp.contains("10.100.10.101")
                || parsedArp.contains("10.58.184.218")
                || parsedArp.contains("192.168.0.123")) {
            throw new AssertionError("parseWlanArpPeers multi-iface mismatch: " + parsedArp);
        }

        PanelSnapshot pUsbSta = buildPanelSnapshot(
                stPanel3d, nowV2 + 50L, true, "10.100.10.200", nowV2, 60.0, 0,
                "rtwlan1", "10.100.10.101", false, 1, false);
        if (!"rtwlan1".equals(pUsbSta.wlanIface)
                || !"USB WiFi".equals(pUsbSta.radioValue)
                || !"wifi".equals(pUsbSta.radioIcon)
                || !"10.100.10.101".equals(pUsbSta.radioSub)) {
            throw new AssertionError("PanelSnapshot USB STA mismatch: " + pUsbSta.signature());
        }
        PanelSnapshot pUsbAp = buildPanelSnapshot(
                stPanel3d, nowV2 + 50L, true, "192.168.43.10", nowV2, 60.0, 0,
                "rtwlan1", "192.168.43.1", true, 1, false);
        if (!"rtwlan1".equals(pUsbAp.wlanIface)
                || !"USB 핫스팟".equals(pUsbAp.radioValue)
                || !"hotspot".equals(pUsbAp.radioIcon)
                || !"192.168.43.1 · 접속 기기 1대".equals(pUsbAp.radioSub)) {
            throw new AssertionError("PanelSnapshot USB AP mismatch: " + pUsbAp.signature());
        }
        String usbStatusJson = buildStatusJsonString(stPanel3d, pkt.toJson(), new LinkedHashSet<String>(), pUsbSta);
        if (!usbStatusJson.contains("\"wlanIface\": \"rtwlan1\"")
                || !usbStatusJson.contains("\"wlanIp\": \"10.100.10.101\"")
                || !usbStatusJson.contains("\"radioValue\": \"USB WiFi\"")) {
            throw new AssertionError("Status JSON missing USB Wi-Fi fields: " + usbStatusJson);
        }

        // 11. Test Comma AutoNaviSpeedSafetyFactor sync & section effective limit (v1.3.10)
        if (parseAutoNaviSpeedSafetyFactorPct("{\"ok\": true, \"values\": {\"AutoNaviSpeedSafetyFactor\": 105}}") != 105
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\":true,\"values\":{\"AutoNaviSpeedSafetyFactor\":\"110\"}}") != 110
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\":true,\"values\":{\"AutoNaviSpeedSafetyFactor\":105.0}}") != 105
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\":true,\"values\":{\"AutoNaviSpeedSafetyFactor\":135}}") != 120
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\":true,\"values\":{\"AutoNaviSpeedSafetyFactor\":70}}") != 80
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\":true,\"values\":{\"AutoNaviSpeedSafetyFactor\":0}}") != -1
                || parseAutoNaviSpeedSafetyFactorPct("{\"ok\": false, \"error\": \"missing\"}") != -1
                || parseAutoNaviSpeedSafetyFactorPct("") != -1
                || parseAutoNaviSpeedSafetyFactorPct(null) != -1) {
            throw new AssertionError("parseAutoNaviSpeedSafetyFactorPct mismatch");
        }
        if (computeEffectiveSectionLimit(100, 100) != 100
                || computeEffectiveSectionLimit(100, 105) != 105
                || computeEffectiveSectionLimit(80, 105) != 84
                || computeEffectiveSectionLimit(100, 200) != 120
                || computeEffectiveSectionLimit(0, 105) != 0) {
            throw new AssertionError("computeEffectiveSectionLimit mismatch");
        }

        setSectionAvgControlEnabled(true);
        setCommaSafetyFactorPct(105, true);
        NavState stSf = new NavState();
        stSf.nRoadLimitSpeed = 100;
        stSf.roadcate = 1;
        stSf.rangeCamInfo = 1;
        stSf.rangeCamSpdLimit = 100;
        stSf.rangeCamDist = 2500;
        stSf.rangeCamAvgMovingSpd = 103; // 103 > 105 - 3 -> locked
        CarrotPacket pSfLocked = buildCarrotPacket(stSf, 400000L);
        if (pSfLocked.nSdiType != 4 || pSfLocked.nSdiBlockType != 2 || pSfLocked.uiSectionReleased
                || pSfLocked.nSdiSpeedLimit != 100 || pSfLocked.nSdiBlockSpeed != 100
                || pSfLocked.uiSectionEffectiveLimit != 105) {
            throw new AssertionError("SafetyFactor=105 avg=103 should remain locked without altering raw limit");
        }
        stSf.rangeCamAvgMovingSpd = 102; // <= 105 - 3 -> released
        CarrotPacket pSfRel = buildCarrotPacket(stSf, 401000L);
        if (pSfRel.nSdiType != 3 || pSfRel.nSdiBlockType != -1 || !pSfRel.uiSectionReleased
                || pSfRel.nSdiSpeedLimit != 100 || pSfRel.nSdiBlockSpeed != 100
                || pSfRel.uiSectionEffectiveLimit != 105) {
            throw new AssertionError("SafetyFactor=105 avg=102 should release");
        }
        stSf.rangeCamAvgMovingSpd = 103; // hysteresis hold (< 105 - 1)
        CarrotPacket pSfHold = buildCarrotPacket(stSf, 402000L);
        if (pSfHold.nSdiType != 3 || pSfHold.nSdiBlockType != -1 || !pSfHold.uiSectionReleased) {
            throw new AssertionError("SafetyFactor=105 avg=103 should hold release");
        }
        stSf.rangeCamAvgMovingSpd = 104; // >= 105 - 1 -> re-engage
        CarrotPacket pSfReengage = buildCarrotPacket(stSf, 403000L);
        if (pSfReengage.nSdiType != 4 || pSfReengage.nSdiBlockType != 2 || pSfReengage.uiSectionReleased) {
            throw new AssertionError("SafetyFactor=105 avg=104 should re-engage flat limit");
        }
        String sfStatusJson = buildStatusJsonString(stSf, pkt.toJson(), new LinkedHashSet<String>(), pUsbSta);
        if (!sfStatusJson.contains("\"commaSafetyFactorPct\": 105")
                || !sfStatusJson.contains("\"commaSafetyFactorSynced\": true")) {
            throw new AssertionError("Status JSON missing commaSafetyFactor fields: " + sfStatusJson);
        }
        setCommaSafetyFactorPct(SAFETY_FACTOR_DEFAULT_PCT, false);
        setSectionAvgControlEnabled(false);

        // 12. Speed bump fallback start distance config, clamping, countdown & status JSON
        if (clampBumpFallbackStartDistM(5) != BUMP_FALLBACK_MIN_DIST_M
                || clampBumpFallbackStartDistM(200) != BUMP_FALLBACK_MAX_DIST_M
                || clampBumpFallbackStartDistM(75) != 75) {
            throw new AssertionError("clampBumpFallbackStartDistM mismatch");
        }
        File testBumpDir = new File(System.getProperty("java.io.tmpdir"), "carrotbridge_bump_test_" + System.nanoTime());
        try {
            if (loadBumpFallbackDistConfig(testBumpDir.getAbsolutePath()) != BUMP_FALLBACK_DEFAULT_DIST_M) {
                throw new AssertionError("Missing bump_fallback_dist.conf should default to " + BUMP_FALLBACK_DEFAULT_DIST_M);
            }
            saveBumpFallbackDistConfig(testBumpDir.getAbsolutePath(), 120);
            if (loadBumpFallbackDistConfig(testBumpDir.getAbsolutePath()) != 120) {
                throw new AssertionError("Saved bump_fallback_dist.conf round-trip failed");
            }
            writeBytesAtomic(new File(testBumpDir, "config/bump_fallback_dist.conf"), "999\n".getBytes(UTF8));
            if (loadBumpFallbackDistConfig(testBumpDir.getAbsolutePath()) != BUMP_FALLBACK_MAX_DIST_M) {
                throw new AssertionError("Out-of-range bump_fallback_dist.conf should clamp to max");
            }
            writeBytesAtomic(new File(testBumpDir, "config/bump_fallback_dist.conf"), "bad\n".getBytes(UTF8));
            if (loadBumpFallbackDistConfig(testBumpDir.getAbsolutePath()) != BUMP_FALLBACK_DEFAULT_DIST_M) {
                throw new AssertionError("Invalid bump_fallback_dist.conf should fall back to default");
            }
        } finally {
            new File(testBumpDir, "config/bump_fallback_dist.conf").delete();
            new File(testBumpDir, "config").delete();
            testBumpDir.delete();
        }
        setBumpFallbackStartDistM(100);
        NavState stBumpCfg = new NavState();
        stBumpCfg.posSpeedKph = 36.0; // 10 m/s
        parseLogcatLine("D/ClusterService(  788): NaviCluster.updateTBTTrapInfo() fixedSpeed: 0 mobileSpeed: 0 overSpeedAlarm: 3 redlineSpeed: 0 nonSpeed: 0 warningZone: 8 curveWarning: 0 mergeWarning: 0 tollGateCurrency: 0 tollGate: 0 displayTG: 0 barGraphLevel: 0 speedLimit: 0 busSpeed: 0 speedLimitType: 0 speedLimitUnit: 1 speedInfoType: 0 warningZone2: 0 warningZone3: 0 warningZone4: 0 displayCountry: 1cameraSafetyAlert59", stBumpCfg, null);
        CarrotPacket bpCfg0 = buildCarrotPacket(stBumpCfg, tBump0);
        CarrotPacket bpCfg1 = buildCarrotPacket(stBumpCfg, tBump0 + 1000L);
        CarrotPacket bpCfgCap = buildCarrotPacket(stBumpCfg, tBump0 + 10000L); // dtSec capped at 2.0s -> -20m
        if (bpCfg0.nSdiType != 22 || bpCfg0.nSdiDist != 100 || bpCfg0.nSdiPlusDist != 100
                || bpCfg1.nSdiDist != 90 || bpCfgCap.nSdiDist != 70) {
            throw new AssertionError("Configured 100m bump logcat mismatch: 0s=" + bpCfg0.nSdiDist + " 1s=" + bpCfg1.nSdiDist + " cap=" + bpCfgCap.nSdiDist);
        }
        NavState stBumpCfgStep = new NavState();
        stBumpCfgStep.posSpeedKph = 36.0; // 10 m/s
        stBumpCfgStep.warningZone = 8;
        CarrotPacket bs0 = buildCarrotPacket(stBumpCfgStep, tBump0);
        CarrotPacket bs1 = buildCarrotPacket(stBumpCfgStep, tBump0 + 1000L);
        CarrotPacket bs2 = null;
        for (int k = 2; k <= 10; k++) {
            bs2 = buildCarrotPacket(stBumpCfgStep, tBump0 + k * 1000L);
        }
        if (bs0.nSdiType != 22 || bs0.nSdiDist != 100 || bs0.nSdiPlusDist != 100
                || bs1.nSdiDist != 90 || bs2 == null || bs2.nSdiDist != BUMP_HOLD_DIST_M) {
            throw new AssertionError("Configured 100m bump fallback countdown mismatch: 0s=" + bs0.nSdiDist + " 1s=" + bs1.nSdiDist + " 10s=" + (bs2 != null ? bs2.nSdiDist : -1));
        }
        NavState stBumpCfgLive = new NavState();
        stBumpCfgLive.posSpeedKph = 36.0;
        stBumpCfgLive.warningZone = 8;
        stBumpCfgLive.camWarnDistM = 40;
        CarrotPacket bsLive = buildCarrotPacket(stBumpCfgLive, tBump0);
        if (bsLive.nSdiDist != 40 || bsLive.nSdiPlusDist != 40) {
            throw new AssertionError("Live warn dist must override configured bump fallback dist: " + bsLive.toJson());
        }
        String bumpStatusJson = buildStatusJsonString(stBumpCfgStep, pkt.toJson(), new LinkedHashSet<String>(), pUsbSta);
        if (!bumpStatusJson.contains("\"bumpFallbackStartDistM\": 100")) {
            throw new AssertionError("Status JSON missing bumpFallbackStartDistM: " + bumpStatusJson);
        }
        setBumpFallbackStartDistM(BUMP_FALLBACK_DEFAULT_DIST_M);

        // 13. Concept E dashboard event kind / blue-vs-red sign active classification tests
        CarrotPacket pEvIdle = new CarrotPacket();
        if (!"idle".equals(StatusDashboardOverlay.resolveEventKind(pEvIdle))
                || StatusDashboardOverlay.isEventActive(pEvIdle)) {
            throw new AssertionError("Idle packet should classify as idle (blue speed sign)");
        }
        int[] evTypes = new int[]{1, 75, 7, 0, 76, 22, 20};
        String[] evExpected = new String[]{"fixed", "fixed", "mobile", "signal", "signal", "bump", "school"};
        for (int i = 0; i < evTypes.length; i++) {
            CarrotPacket pe = new CarrotPacket();
            pe.nSdiType = evTypes[i];
            String got = StatusDashboardOverlay.resolveEventKind(pe);
            if (!evExpected[i].equals(got) || !StatusDashboardOverlay.isEventActive(pe)) {
                throw new AssertionError("nSdiType=" + evTypes[i] + " expected " + evExpected[i] + " got " + got);
            }
        }
        CarrotPacket pEvSec = new CarrotPacket();
        pEvSec.nSdiBlockType = 2;
        pEvSec.uiSectionReleased = true;
        if (!"section".equals(StatusDashboardOverlay.resolveEventKind(pEvSec))
                || !"구간단속 · 탄력 해제".equals(StatusDashboardOverlay.describeEventPill(pEvSec, "section"))) {
            throw new AssertionError("Section smart-release pill classification failed");
        }

        System.out.println("SELF-TEST PASSED! Sample 7706 JSON:\n" + pkt.toJson());
        return 0;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "daemon".equals(args[0])) {
            setProcessArgV0(PROCESS_ARGV0);
            String installDir = args.length >= 2 ? args[1] : "/data/nemesis/apps/carrotnavi.bridge";
            runDaemon(installDir);
        } else if ("update".equals(args[0])) {
            String owner = args.length >= 2 ? args[1] : "GRT47";
            String repo = args.length >= 3 ? args[2] : "HKG_5W_CarrotNavi";
            String branch = args.length >= 4 ? args[3] : "main";
            String installDir = args.length >= 5 ? args[4] : "/data/nemesis/apps/carrotnavi.bridge";
            boolean force = args.length >= 6 && "--force".equals(args[5]);
            int code = runAutoUpdate(owner, repo, branch, installDir, force);
            System.exit(code);
        } else if ("show-ui".equals(args[0])) {
            ensureRamTmpDir();
            writeBytesNoSync(new File(SHOW_UI_TRIGGER_PATH), "1".getBytes(UTF8));
        } else if ("show-update-popup".equals(args[0])) {
            ensureRamTmpDir();
            writeBytesNoSync(new File(SHOW_UPDATE_POPUP_TRIGGER_PATH), "1".getBytes(UTF8));
        } else if ("test-self".equals(args[0])) {
            System.exit(runSelfTest());
        } else {
            System.err.println("Usage: CarrotBridgeMain [daemon|update|show-ui|show-update-popup|test-self]");
            System.exit(2);
        }
    }
}

