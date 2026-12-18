# Mochi Next

The new Mochi phone app (app id `app.mochi.next`). It installs next to the old Mochi app and does not touch it.

- The app holds only the sign-in screen and the link to your server. The menu, agents and every other screen are fetched from your own server on first start (`/app/ui`) and cached on the phone, so later starts are instant and the public APK shows nothing of your setup.
- Everything you send is written to an on-phone outbox first, sent in order with its own key, and replayed safely if the link drops. The link retries within about a second and at once when the network returns. A foreground service keeps it alive.
- Updates come from inside the app: the newest `next-v*` release on GitHub, checked against its SHA256SUMS, installed through Android's installer.
- Quick widget: Ask, Talk, Approve, Browser (press and hold the home screen, choose Widgets).
- Not yet: native voice calls (the Talk button opens the app), live data on every page.
- Builds: a push to branch `mochi-next` makes a debug build; a tag `next-v*` makes a signed release APK on a GitHub release. The signing key is the same secret as Mochi phone.
