# Security

Found a weakness? Please report it privately: open the **Security** tab of this repository and choose **Report a vulnerability**. Include the app's version (*More*, *About AndroViewer*), the phone's model and Android version, and the steps to repeat it. Leave out IDs, passwords and pictures of your screen.

Weaknesses in UltraViewer itself belong to [its maker](https://www.ultraviewer.net/).

## What the app does and doesn't do

- **You agree first.** Each time someone connects, the phone asks before anything is shown, and Android asks once more. If somebody else joins, the picture stops for everybody until you have answered again. After a session ends, the next one asks again.
- **You can disconnect anybody at any time**, in the app, from its notification, or with the tab at the edge of the screen. For this the app reads the names in UltraViewer's own list of connections. It keeps them only while they are connected.
- **Tapping and typing by others** needs the accessibility service, which only you can turn on. The app uses it only while you are sharing.
- **The same service can take pictures of the screen.** The app does that only when Android has stopped the normal picture of a running session, and only for people you have already allowed. If you turn the service on after such a stop, the picture goes on for them without a further question.
- **Copied text** goes from UltraViewer's side to the phone's clipboard, never the other way. Nothing arrives from a visitor before you have allowed them.
- **Sign-in, passwords and the connection** belong to UltraViewer. The app does not read, store or change them and has no server of its own.
- **Downloads** come over HTTPS straight from ultraviewer.net and Microsoft. Microsoft's file must match a known checksum. UltraViewer's file changes with every version, so there the app relies on the secure connection alone.
- Everything UltraViewer stores is inside the app's private folder. Android backups leave it out, and uninstalling the app deletes it.

Whoever sees the shared screen sees all of it, including messages and passwords. Share it only with people you trust, and close UltraViewer from its notification when you do not want to be reachable.
