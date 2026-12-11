# GitHub feedback integration

The existing browser handoff requires no app registration. In builds that use it,
users sign in and submit on GitHub's own page. Back in SugarDot they can track a
SugarDot Issue by URL or number. Tracking verifies that the public issue exists
and displays whether it is open or closed; it does not claim to have submitted
the issue or to verify who opened it. The app remembers the last tracked issue.

App sign-in is under **Settings → GitHub sign-in**, directly below Model service. The right-side Sign in action opens GitHub as soon as the app receives a device code; return to SugarDot to see the code or reopen the page if needed. After authorizing, the row shows the account and a red Sign out action. Builds without a Client ID can open the ordinary GitHub login page but cannot display or store an app account. Draft review, explicit public submission, and issue receipts remain under Optimization feedback.

In an active local chat, explicitly name the SugarDot GitHub repository in one
direct publication instruction (for example, “请把这条优化建议提交到糖点 GitHub”).
Full permission submits directly using the connected account; Ask shows a
one-time approval card for the exact issue, with no session-wide grant.
Read-only and background automation cannot publish. Vague, multiline,
different-repository, discussion, and draft requests do not authorize this
shortcut; use the draft or feedback screen for review. Keep only material
meant to be public.
After successful submission the tool returns the Issue number and link.

## Enable in-app submission (release maintainer only)

1. Register a **GitHub App**, not an OAuth App. Enable **Device Flow** and keep
   expiration enabled for user access tokens. Do not register any callback for
   the device flow or enable webhooks for this feature. The app requests only
   GitHub’s documented `offline_access` device-flow value to require an expiring
   grant; no refresh token is stored. Use GitHub's default Metadata read and **Issues: Read & write**
   repository permissions only.
2. Install the app **only on** `yan450863-ui/SugarDot`. The target is fixed in
   the Android code. User access tokens are additionally constrained by the
   authorizing user's own access.
3. Set the public GitHub App **Client ID** with
   `-Pdsh.githubFeedbackClientId=...` or
   `SUGARDOT_GITHUB_FEEDBACK_CLIENT_ID` in the build environment.
   Do not provide a private key, a client secret, a PAT, or an installation token.
4. On a test build, authorize your GitHub account and confirm the displayed
   `@login`. Check both the owner account and a normal external project user
   before switching the release on. During authorized acceptance testing, use
   a reversible labeled test issue, verify the returned issue number and
   URL against GitHub, verify that refresh reflects GitHub's current state,
   and remove or close the test issue as appropriate. For users who cannot
   submit via the app, the browser path remains available.

The token stays in Android Keystore-backed storage outside key exports and
backups. No refresh token is retained; sign in again when the user token expires.
Local sign-out removes the token on the device. Revoke previously granted
authorization in [GitHub settings](https://github.com/settings/apps/authorizations)
if you also want to remove the grant on GitHub.

SugarDot never retries issue creation automatically. If the request could have
reached GitHub but no receipt was safely recorded, check GitHub before retrying.
A receipt is only marked as submitted when GitHub returns a successful create
response for the exact SugarDot repository. "Closed" reports GitHub state, not
whether the suggestion was implemented.

References: [GitHub App user access token and Device Flow](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app),
[GitHub Issues REST API](https://docs.github.com/en/rest/issues/issues?apiVersion=2022-11-28).
