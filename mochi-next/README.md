# Mochi Next

The new Mochi phone app (app id `app.mochi.next`). It installs next to the old Mochi app and does not touch it.

- v0.1 is a preview: the screens (Home chat, Agents, Browser, Activity, Schedules, Memory brain, Settings and the rest) show sample data. Live data is the next step.
- Sign-in keeps the server address and token in the app's private storage.
- Quick widget: Ask, Talk, Approve, Browser (press and hold the home screen, choose Widgets).
- Builds: a push to branch `mochi-next` makes a debug build; a tag `next-v*` makes a signed release APK on a GitHub release. The signing key is the same secret as Mochi phone.
