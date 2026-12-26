# SugarDot — startup animation (V9)

The approved visual reference is [`startup-animation-preview.html`](startup-animation-preview.html). Download and open it locally to replay, slow down or scrub the animation. It contains a *mock* home screen; the application instead reveals its existing real navigation destination. It is documentation only, not included in the APK or loaded in a WebView.

## Design and implementation

| Time | Motion |
|---|---|
| 0–1.12 s | Twelve points converge, the existing crystal mascot forms. |
| 1.10–1.82 s | Eight straight, angular blue/cyan/lilac circuit paths extend from the crystal, each with a small moving highlight. No extra branching or repeat pulses. |
| 1.73–2.50 s | A circular opening progressively reveals the live screen. The circuit paths and aura disappear; if the empty-home mascot is present, the splash crystal moves into its actual measured position. Other destinations receive a simple logo fade. |

`StartupSplash` is a Canvas overlay composed after the normal navigation host. It reuses `sugar_mascot.xml` rasterized once into a 512×512 cache, the active design-system background, and cached path geometry; there is no new dependency, separate activity, artificial engine wait, or network fetch. Transient effects are software-composited into two reusable transparent raster buffers bounded to 600×1100 pixels, at approximately 30 fps on the authored wall-clock timeline. Only the resulting bitmap is composited over the real navigation surface, avoiding complex GPU path/gradient/clip operations during launch. The system launch screen remains in place until Android's normal exit. The current product's main theme is light; the overlay follows `Dsh.colors` rather than changing theme selection. The existing idle-home particle simulation is paused only for the overlay's lifetime to avoid two full-screen animation loops, and then resumes automatically.

The overlay is a maximum 2.5-second authored timeline after its first frame (excluding Android's own launch screen), only on a normal launcher entry at the first main Activity creation in the process. Restored activities, other entry intents, warm resumes and users with system animations disabled or touch exploration enabled skip it. Touch down anywhere, Back, a new intent or backgrounding dismisses it immediately; the first touch is consumed by the overlay rather than activating a control behind it. Android's own system launch surface is outside the app's touch handling. Engine warm-up, credential checks and navigation still execute underneath. The empty-home mascot only changes visibility transiently during the hand-off; its lasting layout and style, chat controls, sub-agent skins and engine are unchanged.

## Review checklist

- Cold launch from launcher: compare all three phases with the V9 reference and check for flicker between the system splash and first frame.
- Warm resume / activity recreation: no repeated custom animation. Tap or Back during animation: normal destination becomes available immediately.
- Notification/deep link/shortcut: direct navigation, no custom splash. New-intent or background during animation: no stale overlay on return.
- System animator duration scale zero and TalkBack touch exploration: skip the custom animation. Test small screens, landscape and large fonts.
- Existing account (empty home): verify the crystal hand-off is aligned and no second crystal flashes. First-time setup: reveal onboarding, not a simulated home screen.
- Confirm the existing engine, login flow, sessions, and sub-agent skins remain unaffected.

Focused unit tests: `StartupMotionTest` covers the launch gate, major timeline stages and circuit progress/fade. The visual and lifecycle checklist requires device testing.
