"""v1.7.32 隐性问题修复的源码契约测试（不依赖真机，锁住关键行为不被改回去）。"""
from pathlib import Path
import unittest

PROJECT = Path(__file__).resolve().parents[1]
SRC = PROJECT / 'src/io/github/lex0m/lexin'


def read(name):
    return (SRC / name).read_text(encoding='utf-8')


class HardeningTests(unittest.TestCase):
    def test_storage_atomic_flush_and_init_retry(self):
        s = read('Storage.java')
        self.assertIn('DATA_FILE + ".tmp"', s)
        self.assertIn('tmp.renameTo(f)', s)
        self.assertIn('getFD().sync()', s)
        self.assertIn('FLUSH_LOCK', s)
        init = s[s.index('static void init(Context ctx)'):s.index('private static void purgeLegacyPrefs')]
        self.assertGreater(init.index('inited = true'), init.index('if (hostSide)'))
        self.assertIn('hostSide) {', init)

    def test_module_process_picker_and_theme_result(self):
        ip = read('ImagePicker.java')
        self.assertNotIn('import de.robv.android.xposed', ip)
        self.assertIn('if (Storage.isHostSide()) ensureHook();', ip)
        self.assertIn('static void handleResult(', ip)
        self.assertIn('private static final class HostHook', ip)
        th = read('ThemeActivity.java')
        self.assertIn('onActivityResult', th)
        self.assertIn('ImagePicker.handleResult(this, requestCode, resultCode, data)', th)
        self.assertIn('Ui.edgeToEdge(this, false)', th)

    def test_settings_panel_single_dismiss_listener(self):
        sp = read('SettingsPanel.java')
        self.assertEqual(sp.count('setOnDismissListener'), 1)
        i = sp.index('setOnDismissListener')
        self.assertIn('Beautify.setPanelOpen(false)', sp[i:i + 900])
        self.assertIn('lastScrollY = sc.getScrollY()', sp[i:i + 900])

    def test_watchjob_waits_for_drain(self):
        wj = read('WatchJob.java')
        self.assertIn('WorkDirWatcher.installObserver(this)', wj)
        self.assertIn('WorkDirWatcher.drain(this, new Runnable()', wj)
        self.assertLess(wj.index('WorkDirWatcher.drain(this, new Runnable()'), wj.index('jobFinished(params, false)'))
        self.assertIn('return true;', wj)
        wd = read('WorkDirWatcher.java')
        self.assertIn('installObserver(Context ctx)', wd)
        self.assertIn('finishDrain(', wd)
        self.assertIn('DRAIN_WAITERS', wd)

    def test_ui_edge_to_edge_appearance_and_ime(self):
        ui = read('Ui.java')
        self.assertIn('edgeToEdge(android.app.Activity a, boolean darkSurface)', ui)
        self.assertIn('setSystemBarsAppearance', ui)
        self.assertIn('WindowInsets.Type.ime()', ui)
        self.assertIn('setNavigationBarContrastEnforced(false)', ui)
        self.assertIn('windowBackground(android.app.Activity a, int color)', ui)
        self.assertIn('Ui.windowBackground(this, Ui.BG)', read('SettingsActivity.java'))

    def test_receiver_validates_before_side_effects(self):
        cr = read('CfgReceiver.java')
        self.assertLess(cr.index('Sig.ok('), cr.index('Storage.init(context)'))
        self.assertIn('BgProvider.writeStatus(context, statusText)', cr)
        bp = read('BgProvider.java')
        self.assertIn('resolveHostUid()', bp)
        self.assertIn('static boolean writeStatus(', bp)
        self.assertIn('STATUS_LOCK', bp)

    def test_status_provider_first_and_init_isolation(self):
        f = read('Features.java')
        self.assertIn('deliverStatus(ctx, sb)', f)
        self.assertIn('"pushStatus"', f)
        self.assertIn('CfgBus.pushStatus(ctx, text)', f)
        la = read('LexinApp.java')
        self.assertGreaterEqual(la.count('try {'), 5)
        self.assertIn('Log.setRuntime(Storage.diag())', la)

    def test_module_installed_negative_not_cached_forever(self):
        env = read('Env.java')
        self.assertIn('moduleProbeAt', env)
        self.assertIn('if (r) moduleInstalledCache = Boolean.TRUE;', env)
        self.assertNotIn('moduleInstalledCache = v;', env)

    def test_channel_armed_flags_only_after_success(self):
        cb = read('CfgBus.java')
        self.assertLess(cb.index('registerReceiver(r, f, Context.RECEIVER_EXPORTED)'), cb.index('armed = true;'))
        br = read('Bridge.java')
        self.assertIn('receiverArmed', br)
        self.assertIn('lifecycleArmed', br)
        self.assertIn('armed = receiverArmed && lifecycleArmed;', br)

    def test_log_and_loaders_safe_in_module_process(self):
        lg = read('Log.java')
        self.assertNotIn('import de.robv.android.xposed', lg)
        self.assertIn('Class.forName("de.robv.android.xposed.XposedBridge"', lg)
        ld = read('Loaders.java')
        self.assertNotIn('de.robv.android.xposed.XposedBridge.class.getClassLoader()', ld)
        self.assertIn('Class.forName("de.robv.android.xposed.XposedBridge"', ld)

    def test_loader_switch_rehooks_and_resets_dexkit(self):
        f = read('Features.java')
        self.assertIn('DexFind.resetBridge()', f)
        self.assertNotIn('if (loaderAdopted) return;', f)
        self.assertIn('ClassLoader appCl = null;', read('Entry.java'))
        d = read('DexFind.java')
        self.assertIn('static void resetBridge()', d)
        self.assertIn('bridge = null;', d)

    def test_boot_and_upgrade_compensation(self):
        m = (PROJECT / 'AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertIn('android.intent.action.QUICKBOOT_POWERON', m)
        self.assertIn('android.intent.action.MY_PACKAGE_REPLACED', m)
        b = read('BootReceiver.java')
        self.assertIn('MY_PACKAGE_REPLACED', b)
        self.assertIn('if (upgraded) return;', b)

    def test_wxaccount_never_creates_wechat_named_prefs_in_module_process(self):
        w = read('WxAccount.java')
        self.assertIn('if (pkg == null || !Veil.HOST.equals(pkg)) return null;', w)

    def test_holo_restores_original_state(self):
        h = read('Holo.java')
        self.assertIn('private static final class St', h)
        self.assertIn('lp0.format = st.format;', h)
        self.assertIn('w.setBackgroundDrawable(st.bg)', h)
        self.assertNotIn('0xFFEDEDED', h)

    def test_forward_queue_and_dbguard_safety(self):
        s = read('SnsForward.java')
        self.assertIn('requeue(next);', s)
        d = read('DbGuard.java')
        self.assertNotIn('content.contains("撤回")', d)
        self.assertIn('ContentValues out = new ContentValues(values);', d)
        self.assertIn('a[1] = out;', d)

    def test_module_reachable_provider_fallback_and_api29_notice(self):
        c = read('CfgBus.java')
        self.assertIn('return out != null && out.getBoolean("ok", false);', c)
        w = read('WorkDirWatcher.java')
        self.assertIn('SDK_INT >= 30) Notice.askAllFiles(ctx)', w)
        n = read('Notice.java')
        self.assertIn('static synchronized void askAllFiles', n)
        self.assertIn('askedAllFiles = true;', n)

    def test_provider_backoff_and_host_mirror_fallback(self):
        s = read('Storage.java')
        self.assertIn('providerBlockedUntil', s)
        self.assertIn('static boolean providerAllowed()', s)
        self.assertIn('static void providerFailed()', s)
        self.assertIn('private static void writeHostPrefs()', s)
        self.assertIn('writeHostPrefs();', s)
        self.assertIn('if (!hostWon && (prefsPull > 0 || provOk.get() > 0)) purgeHostPrefs();', s)
        f = read('Features.java')
        self.assertIn('if (Storage.providerAllowed()) {', f)
        self.assertIn('Storage.providerFailed();', f)

    def test_env_framework_lookup_tries_multiple_loaders(self):
        e = read('Env.java')
        self.assertIn('private static Class<?> xpClass(String name)', e)
        self.assertIn('de.robv.android.xposed.XposedBridge.class', e)
        self.assertIn('Thread.currentThread().getContextClassLoader()', e)

    def test_diagnosis_does_not_trigger_dexkit_scans(self):
        a = read('Anchors.java')
        self.assertIn('private static boolean okNoScan(String slot)', a)
        summary = a[a.index('static String summary()'):a.index('static Map<String, String> features()')]
        self.assertIn('okNoScan(f[i])', summary)
        detail = a[a.index('static String detail()'):a.index('static String summary()')]
        self.assertIn('okNoScan(f[i])', detail)
        self.assertNotIn('yes = ok(f[i])', detail)

    def test_host_mirror_revision_and_purge_protection(self):
        s = read('Storage.java')
        self.assertIn('mem.containsKey(K_REV)', s)
        self.assertIn('if (!K_REV.equals(k) && !hostMirrorKey(k)) continue;', s)
        self.assertIn('boolean hostWon = false;', s)
        self.assertIn('if (!hostWon && (prefsPull > 0 || provOk.get() > 0)) purgeHostPrefs();', s)
        self.assertIn('&& pendingVal.isEmpty()', s)

    def test_panel_diagnosis_export_thread_is_started(self):
        sp = read('SettingsPanel.java')
        i = sp.index('Diagnosis.export(host)')
        chunk = sp[i:i + 1500]
        self.assertIn('}).start();', chunk)

    def test_status_note_unchanged_does_not_push(self):
        s = read('Status.java')
        note = s[s.index('static void note(String feature, String text)'):s.index('static boolean consumeNoteDirty()')]
        self.assertIn('if (text == null ? prev == null : text.equals(prev)) return;', note)
        self.assertLess(note.index('text.equals(prev)'), note.index('Features.pushSoon()'))

    def test_no_permission_drain_skips_thread_and_throttles_log(self):
        w = read('WorkDirWatcher.java')
        self.assertIn('lastNoPermAt', w)
        drain = w[w.index('static void drain(final Context ctx, final Runnable done)'):w.index('private static void finishDrain')]
        self.assertIn('if (!hasAllFiles(ctx)) {', drain)
        self.assertLess(drain.index('if (!hasAllFiles(ctx)) {'), drain.index('draining.compareAndSet'))
        self.assertIn('now - lastNoPermAt > 5000L', drain)

    def test_adblock_hook_callbacks_guarded(self):
        a = read('AdBlock.java')
        chunks = a.split('protected void beforeHookedMethod(MethodHookParam p)')[1:]
        self.assertEqual(len(chunks), 3)
        for c in chunks:
            self.assertIn('try {', c[:200])


if __name__ == '__main__':
    unittest.main(verbosity=2)
