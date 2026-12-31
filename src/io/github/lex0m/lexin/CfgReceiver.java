package io.github.lex0m.lexin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 模块侧的配置总线接点（manifest 静态注册，平时不占进程）。
 *
 * 只有两条 action 会被理会，其余一律无视：
 *   {@link CfgBus#REQ} 微信要全量 → 直接把 .cfg 的镜像推回去
 *   {@link CfgBus#PUT} 微信改一项 → 落盘 .cfg，再推一份最新全量
 *
 * 为什么用静态接收器：微信发广播时模块进程多半没起来，动态注册没人收；
 * 静态注册由系统按需拉起，是"配置能跨进程又不落微信目录"的唯一活路。
 */
public class CfgReceiver extends BroadcastReceiver {

    /**
     * 语音转码线程池（单线程就够：一次只转一条，几十毫秒）。
     *
     * 为什么用 goAsync 而不是起 Service：Android 12+ 拒绝后台应用启动前台服务
     * （ForegroundServiceStartNotAllowedException），而"另一个 pid 的应用替微信发起"
     * 更会被判后台。BroadcastReceiver.goAsync() 允许在 10 秒预算内自由开线程，
     * silk→mp3 远低于这个量级，是唯一"零界面且不被系统拦"的路。
     */
    private static final java.util.concurrent.ExecutorService EXPORT =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            String a = intent.getAction();
            if (a == null) return;
            // v1.7.32：先验签、再产生任何副作用。以前任意 App 发一条同名广播
            // （action 是短串，容易撞/被猜）也会拉起 Storage.init 与信箱监听、
            // 起后台线程扫目录。未通过校验的广播直接丢弃，不初始化、不装监听。
            final boolean isReq = CfgBus.REQ.equals(a);
            final boolean isPut = CfgBus.PUT.equals(a);
            final boolean isPutAll = CfgBus.PUT_ALL.equals(a);
            final boolean isVoice = CfgBus.VOICE_REQ.equals(a);
            final boolean isStatus = CfgBus.STATUS.equals(a);
            if (!isReq && !isPut && !isPutAll && !isVoice && !isStatus) return;

            String voiceName = null;
            byte[] voiceBytes = null;
            int voiceKbps = 48;
            boolean testMode = false;
            String putKey = null, putVal = null;
            java.util.ArrayList<String> putAll = null;
            String statusText = null;

            if (isReq) {
                if (!Sig.ok(a, intent.getStringExtra(CfgBus.EXTRA_SIG))) return;
            } else if (isPut) {
                putKey = intent.getStringExtra(CfgBus.EXTRA_KEY);
                putVal = intent.getStringExtra(CfgBus.EXTRA_VAL);
                if (putKey == null || putVal == null) return;
                if (!Sig.ok(a + "|" + putKey + "|" + putVal,
                        intent.getStringExtra(CfgBus.EXTRA_SIG))) return;
            } else if (isPutAll) {
                putAll = intent.getStringArrayListExtra(CfgBus.EXTRA_KV);
                if (putAll == null || putAll.isEmpty()) return;
                if (!Sig.ok(CfgBus.payloadAll(putAll),
                        intent.getStringExtra(CfgBus.EXTRA_SIG))) return;
            } else if (isVoice) {
                voiceBytes = intent.getByteArrayExtra(CfgBus.EXTRA_BYTES);
                String n = intent.getStringExtra(CfgBus.EXTRA_NAME);
                voiceName = n == null ? "voice" : n;
                voiceKbps = intent.getIntExtra(CfgBus.EXTRA_KBPS, 48);
                if (voiceBytes == null) {
                    try {
                        if (Log.runtimeOn()) {
                            String b64 = intent.getStringExtra("yb");
                            if (b64 != null && !b64.isEmpty()) {
                                voiceBytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
                                testMode = true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!testMode && !Sig.ok(CfgBus.VOICE_REQ + "|" + voiceName + "|" + voiceKbps + "|"
                        + (voiceBytes == null ? 0 : voiceBytes.length),
                        intent.getStringExtra(CfgBus.EXTRA_SIG))) return;
                if (voiceBytes == null || voiceBytes.length == 0) return;
            } else { // isStatus
                statusText = intent.getStringExtra(CfgBus.EXTRA_VAL);
                if (statusText == null || statusText.isEmpty()) return;
                if (!Sig.ok(a + "|" + statusText,
                        intent.getStringExtra(CfgBus.EXTRA_SIG))) return;
            }

            Storage.init(context);
            // v1.7.27：这条广播已经把模块进程拉起来了 —— 顺手把信箱监听装上，
            // 免得多一次冷启动（进程随后被回收也不影响已处理的文件）。
            try { WorkDirWatcher.install(context); } catch (Throwable ignored) { }
            if (CfgBus.REQ.equals(a)) {
                CfgBus.pushAll(context, Storage.snapshot());
            } else if (CfgBus.PUT.equals(a)) {
                Storage.putEncoded(putKey, putVal);
                CfgBus.pushAll(context, Storage.snapshot());
            } else if (CfgBus.PUT_ALL.equals(a)) {
                // v1.7.24：宿主侧"整份推回"（启动收敛 / 纠偏）。一条广播落一整套，不逐项刷盘。
                Storage.applyBulkEncoded(putAll);
                CfgBus.pushAll(context, Storage.snapshot());
            } else if (CfgBus.VOICE_REQ.equals(a)) {
                // ── 语音转 MP3（v1.7 零界面链路）──
                final Context app = context.getApplicationContext() == null
                        ? context : context.getApplicationContext();
                final byte[] data = voiceBytes;
                final String nm = voiceName;
                final int kbps = voiceKbps;
                final PendingResult pr = goAsync();
                EXPORT.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            VoiceExport.R r = VoiceExport.convert(app, data, nm, kbps);
                            String payload;
                            if (r.ok()) {
                                // 微信侧只负责显示，不再需要知道任何路径细节
                                payload = "ok|" + r.shown + "|" + r.size + "|" + r.seconds;
                            } else {
                                payload = "err|" + (r.err == null ? "未知错误" : r.err) + "|-|-";
                            }
                            CfgBus.pushVoiceResult(app, payload);
                            Log.a("voice-export: " + payload);
                        } catch (Throwable t) {
                            try {
                            CfgBus.pushVoiceResult(app, "err|" + t.getClass().getSimpleName() + "|-|-");
                            } catch (Throwable ignored) {
                            }
                        } finally {
                            pr.finish();     // 必须收尾，否则系统会记一次"接收器超时"
                        }
                    }
                });
            } else if (CfgBus.STATUS.equals(a)) {
                // 微信侧推来的适配状态：原样落盘，面板读的时候零解析
                BgProvider.writeStatus(context, statusText);
            }
        } catch (Throwable ignored) {
            // 接收器里绝不抛：抛出去会让系统判成 ANR
        }
    }
}
