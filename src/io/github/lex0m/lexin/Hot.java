package io.github.lex0m.lexin;

import android.app.Activity;

/**
 * 热生效（v1.7.24）。
 *
 * 用户报的「开关点了没用」有两个完全不同的原因，以前面板把它们混成了一句"重启微信才挂"：
 *
 *   ① **运行期闸门**：功能已经挂上 hook，回调里读配置决定做不做。
 *      这类开关本来就能即时生效 —— 但面板没验证，用户只能"感觉"。
 *   ② **安装期闸门**：为了减少 hook 数量（减少检测面），{@code Steps / FloatingFooter /
 *      FloatingFooter / AutoVoiceText / BatchLabel / PatGuard / Beautify / Theme}
 *      在安装时就判断了开关，关着就一个 hook 都不挂。
 *      于是**打开开关之后什么都不发生**，必须重启微信 —— 这才是"开关无效"的主因。
 *
 * 这个类把「开关 → 该装什么」变成一张显式的表：打开时立刻补装（install 都做了幂等），
 * 关闭时走运行期闸门 + 需要还原的界面显式还原。返回值直接当提示文案用，
 * 面板不需要再猜"到底生效没有"。
 *
 * 原则：**只补装，不卸载**。Xposed 没有可靠的"卸 hook"手段，硬卸只会在宿主里留下半截 trampoline；
 * 运行期闸门 + 界面还原已经能做到"关掉就不起作用"，比假装卸载安全得多。
 */
final class Hot {

    /** 可执行的一步（补装 / 还原）；异常一律吞掉，绝不影响宿主。 */
    private interface Job {
        void run() throws Throwable;
    }

    /**
     * 打开/关闭一个开关，并返回一句可以直接 toast 的结论。
     *
     * @param host 面板所在的 Activity（还原当前窗口时要用；可以为 null）
     */
    static String apply(Activity host, String key, boolean on) {
        String r = dispatch(host, key, on);
        try {
            Features.pushStatusToPanel();     // 让面板上的三态立刻反映"装上了没有"
        } catch (Throwable ignored) {
            // 推不动不影响开关本身
        }
        return r;
    }

    private static String dispatch(Activity host, String key, boolean on) {
        if (key == null) return on ? "已打开" : "已关闭";
        String k = key;

        // ── 聊天行为 ──
        if (Prefs.K_RECALL.equals(k)) {
            return go("消息防撤回", on, "下一条撤回消息就能看到", new Job() {
                public void run() { AntiRecall.install(); }
            }, new Job() {
                public void run() { DbGuard.install(); }
            });
        }
        if (Prefs.K_MOMENTS.equals(k)) {
            return go("朋友圈保留", on, new Job() {
                public void run() { SnsGuard.install(); }
            });
        }
        if (Prefs.K_ADS.equals(k)) {
            return go("去广告", on, new Job() {
                public void run() { AdBlock.install(); }
            });
        }
        if (Prefs.K_MEDIA.equals(k)) {
            return go("自动查看原图", on, new Job() {
                public void run() { MediaSaver.install(); }
            });
        }
        if (Prefs.K_LIMITS.equals(k)) {
            return go("放宽本地限制", on, new Job() {
                public void run() throws Throwable { Limits.install(); }
            });
        }
        if (Prefs.K_SCAN.equals(k)) {
            return go("解除扫码限制", on, new Job() {
                public void run() { ScanUnlock.install(); }
            });
        }

        // ── 表情玩法 ──
        if (Prefs.K_DICE.equals(k) || Prefs.K_FIST.equals(k)) {
            return go("骰子/猜拳", on, new Job() {
                public void run() { EmojiGame.install(); }
            });
        }
        if (Prefs.K_PAT_BLOCK.equals(k)) {
            return go("拍一拍防误触", on, "下次双击头像时生效", new Job() {
                public void run() { PatGuard.install(); }
            });
        }

        // ── 转发增强 ──
        if (Prefs.K_FWD_MENU.equals(k) || Prefs.K_FWD_SELECT.equals(k)) {
            return go("转发增强", on, new Job() {
                public void run() { ForwardPlus.install(); }
            });
        }

        // ── 语音 / 底栏 / 标签 ──
        if (Prefs.K_VOICE_TEXT.equals(k)) {
            return go("自动语音转文字", on, "下一条语音到达时生效", new Job() {
                public void run() { AutoVoiceText.install(); }
            });
        }
        if (Prefs.K_BATCH_LABEL.equals(k)) {
            return go("批量分类标签", on, new Job() {
                public void run() { BatchLabel.install(); }
            });
        }
        if (Prefs.K_FLOAT_FOOTER.equals(k)) {
            if (!on) {
                FloatingFooter.restoreAll();
                return "已关闭（当前聊天页已还原，新开的页面保持原生）";
            }
            return go("悬浮聊天底栏", true, "重进聊天页可见", new Job() {
                public void run() { FloatingFooter.install(); }
            });
        }
        if (Prefs.K_HOME_FLOAT_TAB.equals(k)) {
            if (!on) {
                HomeFloatingTab.restoreAll();
                return "已关闭（主页底栏已还原，重进主页确认）";
            }
            return go("主页悬浮底栏", true, "重进主页可见", new Job() {
                public void run() { HomeFloatingTab.install(); }
            });
        }

        // ── 运动步数 ──
        if (Steps.K_ON.equals(k)) {
            return go("运动步数", on, "重进微信运动查看", new Job() {
                public void run() { Steps.install(); }
            });
        }

        // ── 界面 ──
        if (Prefs.K_THEME.equals(k)) {
            if (!on) {
                refreshUi(host);
                return "已关闭美化（当前页已还原，翻页后全部恢复原生）";
            }
            // 美化没有独立的 Status 行（它体现在"界面有没有变"上），所以不走 go() 的成功判据：
            // 装完刷新当前页，结论只说"已应用 + 翻页确认"。
            int ok = 0;
            try {
                Beautify.install();
                ok++;
            } catch (Throwable ignored) {
                // 单条失败继续
            }
            try {
                Theme.install();
                ok++;
            } catch (Throwable ignored) {
                // 同上
            }
            refreshUi(host);
            return ok > 0 ? "已开启美化（当前页已刷新，翻页后全部页面生效）"
                    : "美化挂点没装上（当前微信版本可能变了，面板里其它项照常）";
        }
        if (isSkinKey(k)) {
            // 单项美化开关：确保挂点已装，再刷新当前页
            if (on) {
                try {
                    Beautify.install();
                } catch (Throwable ignored) {
                    // 装不上就只刷新（挂点没挂时刷新也不会出错）
                }
            }
            refreshUi(host);
            return on ? "已应用（当前页已刷新）" : "已关闭（当前页已刷新）";
        }
        if (Holo.K_HOLO.equals(k) || Holo.K_HOLO_ALPHA.equals(k)) {
            if (on) {
                try {
                    Holo.install();
                } catch (Throwable ignored) {
                    // 同上
                }
            }
            if (host != null && host.getWindow() != null) {
                try {
                    Holo.refresh(host.getWindow());
                } catch (Throwable ignored) {
                    // 仅外观
                }
            }
            return on ? "已应用（当前页已刷新，翻页后全部页面生效）" : "已关闭（当前页已还原）";
        }

        // ── 隐蔽 ──
        if (Prefs.K_STEALTH.equals(k)) {
            if (!on) return "环境隐蔽是常开项，面板已不再提供关闭";
            int n = 0;
            try {
                n += Veil.install();
            } catch (Throwable ignored) {
                // 一条失败不影响另一条
            }
            try {
                Stealth.install();
            } catch (Throwable ignored) {
                // 同上
            }
            return n > 0 ? "已加强隐蔽（" + n + " 处通用面）" : "隐蔽项已是最新";
        }

        // ── 其它（诊断、低风险…）：纯配置项，运行期读取，无需补装 ──
        return on ? "已打开（即时生效）" : "已关闭（即时生效）";
    }

    /** 界面类单项开关的键集合。 */
    private static boolean isSkinKey(String k) {
        return Beautify.K_CORNER_ON.equals(k) || Beautify.K_BLUR_ON.equals(k)
                || Beautify.K_CARD_ON.equals(k) || Beautify.K_CARD_GLASS.equals(k)
                || Beautify.K_CARD_BLUR_ON.equals(k) || Beautify.K_BG.equals(k);
    }

    /**
     * 真·补装 + 结论。
     *
     * 顺序很重要：先看"是不是早就装上了"（那就只是运行期闸门，立刻生效），
     * 再补装；补装后必须重新读 Status —— 因为补装可能因为锚点缺失而失败，
     * 这时候要如实说"未适配"，而不是"已生效"。
     */
    private static String go(String feature, boolean on, Job... jobs) {
        return go(feature, on, null, jobs);
    }

    /**
     * @param hint 补装成功后"什么时候能看到效果"（不给就说立刻生效）
     */
    private static String go(String feature, boolean on, String hint, Job... jobs) {
        if (!on) {
            return "已关闭（" + feature + " 立刻停止；已经画好的界面重进页面后恢复）";
        }
        boolean before = Status.ok(feature);
        if (!before) {
            for (Job j : jobs) {
                try {
                    j.run();
                } catch (Throwable ignored) {
                    // 单步失败继续下一步
                }
            }
        }
        boolean after = Status.ok(feature);
        if (after) {
            String when = hint == null || hint.isEmpty() ? "立刻生效" : hint;
            return before ? "已生效（运行期开关，" + when + "）"
                    : "已补装，不用重启微信（" + when + "）";
        }
        String note = Status.note(feature);
        return "未适配：" + (note == null || note.isEmpty() ? "当前微信版本找不到挂点" : note);
    }

    /** 刷新当前窗口：美化重绘 + 主题条重算。失败无所谓（翻页也会刷新）。 */
    private static void refreshUi(Activity host) {
        if (host == null) return;
        try {
            if (host.getWindow() != null) {
                Beautify.refresh(host.getWindow().getDecorView());
            }
        } catch (Throwable ignored) {
            // 仅外观
        }
    }

    private Hot() {}
}
