# Everything Samtal does

The short version is in the [README](../README.md); what is still missing is in the
[roadmap](../ROADMAP.md) and the known limits in
[IMPLEMENTATION_STATUS.md](../IMPLEMENTATION_STATUS.md#known-implementation-limits).

## Messaging
- Text, photos, videos, files and hold-to-record voice messages (slide up to
  record hands-free), with an in-app photo/video viewer.
  A recording can take an emoji with it, sent as its caption.
- A camera in the app for photos and videos, with the zoom steps the phone's
  camera has.
- Voice message transcripts, made on the phone itself; phones without
  on-device speech recognition don't show the option.
- Translate: long-press a message in another language; the original is one tap
  away. The phone does it itself, offline once Android has the language, and
  phones that can't don't show it. Details → Translate messages offers it under
  every such message, or never, per conversation.
- Read aloud: long-press a message, or ⋮ → Read unread aloud, with pause and
  stop. It uses the phone's text-to-speech and asks before using a voice that
  needs the network.
- GIFs and stickers from the composer's Emoji / GIFs / Stickers panel, backed
  by Matrix image packs (yours, the room's, and packs you enabled from other
  rooms); add your own from your photos. Stickers show without a bubble and
  GIFs play in place.
- GIFs and stickers from your keyboard's own search go straight into a message.
- Chat themes: colors and a wallpaper for one conversation, drawn or a photo of
  yours, with a preview before you apply them; only you see them.
- Your phone's contacts: add someone from their card, find people who have a
  Matrix address in New chat, and let Do Not Disturb know who is writing.
- People on iMessage, through Beeper, by the names and pictures your contacts have
  for them, found by phone number or email address.
- Long-press for reactions and Reply, Forward, Copy, Edit, Delete, Select more
  and Info; swipe a message to reply.
- Typing dots, "Read" / "Seen by N" receipts, link previews, a full emoji
  picker and search inside a conversation; older history loads as you scroll
  up, and a round button jumps back to the newest message, counting what
  arrived meanwhile.
- Encrypted direct chats and groups; star messages and find them later.
- Rooms that aren't encrypted, such as public ones, are marked in the list and
  above the message box; no calls or live location are started from them.
- Tap someone's picture beside a message to see who they are, write to them or
  block them.
- Message requests: an invitation shows above your conversations and as a
  notification; accept, decline or block, and strangers' pictures aren't loaded
  before that.
- Polls: ask a question from the composer's ⊕, with one or several answers to
  choose and the votes open or hidden until the end; vote, change your vote, see
  who chose what, and end your own poll.
- What Samtal can't show (a call from an older app, an album, a message it can't
  read) leaves a line saying so.
- Pinned messages: the newest pin shows under the title, tap it to go there and
  again for the next; pin or unpin from a long press where your role allows it,
  and find all of them in the conversation's details.
- Threads: a message that has one shows "3 replies"; the thread opens on its own
  screen, where you read and answer it with its own draft and read state. ⋮ →
  Threads lists them all, new replies show above the messages, and a
  notification about a thread opens that thread.
- Spaces you joined are chips above your conversations and in search: tap one to
  see only what is in it, inner spaces included.
- Labels: hold conversations, then ⋮ → Labels, to sort them under names of your
  own. A label is a chip above the list; the pencil after the chips renames or
  deletes it, keeps its conversations out of the main list, or limits what they
  notify for. Your other devices have the same labels.
- Bridged conversations carry the picture their bridge gives the network
  (WhatsApp, Signal, Telegram and so on), each network has a chip, and Details says that messages
  are encrypted to the bridge and not all the way to the person.
- Messages from bridges show who really wrote them, missed calls, the link
  previews they came with, transcripts of voice messages where the network has
  them, and view-once photos and videos (opening those needs a Beeper account).
- Sign in to an existing Beeper account with a code sent to your email. This is
  unofficial: Beeper doesn't make or support Samtal.
- On a Beeper account, New chat can start a chat by phone number on WhatsApp,
  Signal or Telegram, through your bridges. Type the number with `+` and the
  country code.
- On a Beeper account, Settings → Bridges shows each of your bridges and whether
  its logins are connected. It only reads: you sign in, sign out and reconnect
  in Beeper's app.
- Type @ in a group to mention someone: they are notified by name, and mentions
  show in bold.
- A conversation that moved to a new room says so, and "Go to the new one" joins
  it with your pin, labels, mute, colors and draft. The list then shows only the
  new one, which leads back to the earlier messages.
- Unsent text is kept as a draft, also after a restart, and shows in the list as
  "Draft: …".
- Long-press a message → Remind me, for a notification about it later.
- Turn off read receipts or typing indicators in Settings.
- Formatted messages show their bold, italic, struck-through and code text,
  lists and links, in the conversation and in the list's previews. Markdown that
  others (many bots) send without a formatted version is read too.
- English, German, Russian, Simplified Chinese, French and Swedish: the phone's
  language, or another one for Samtal alone (Settings → Language).
- Settings → Developer options shows the version and how sync is doing (counts
  only), and shares a debug log with IDs, servers and tokens replaced.
- Verify someone by comparing emoji (conversation Details → End-to-end encrypted).
- Send your location once, or share it in real time for an hour, the rest of the
  day or a time you set, on a live OpenStreetMap map; or send a contact,
  encrypted; tap a reaction to see who left it.
- Suggested replies to common English messages, worked out on the device.
- A color theme per conversation, pinch to zoom the text, large emoji, and
  full-screen effects for festive messages (Settings can turn them off).
- Tap a picked photo to crop, turn or draw on it; text under a single photo or
  video goes out as its caption. Settings → Photo quality sends photos smaller
  (the default) or as the original file.
- Pick up to 20 photos and videos at once, or drag text, photos and files into a
  conversation from another app in split screen.
- With a hardware keyboard Enter sends and Shift+Enter starts a new line; Ctrl+N
  starts a chat, Ctrl+F searches and Ctrl+comma opens Settings.
- Picked photos, videos and files wait in the composer beside your text until
  you tap Send (or hold it to schedule them together).
- Details gathers a conversation's photos and videos, files and links, looking
  further back as you scroll; each leads back to its message.
- Undo send (off by default, in Settings): a message waits 5, 10 or 30 seconds
  with Undo next to it, which puts text and attachments back in the composer.
  It still goes out if you close Samtal meanwhile.
- Hold Send to schedule a message for later (quick times or a date and
  time); it waits on your phone, shows under the conversation with Send now /
  Update / Delete, and goes out encrypted when the time comes. Matrix has no
  server to hold it: the phone must be on and connected then.

## Conversation list
- Snippets, relative times and unread badges; search across every conversation's
  messages, on the device, with Unread, Starred and Groups filters. Messages that couldn't be sent are marked.
- A home screen widget with your newest conversations, in your wallpaper's colors,
  with a preview in the widget picker.
- New chat and Search on a long press of Samtal's icon, and a New chat tile for
  Quick Settings.
- Snooze a conversation until later today, tomorrow, the weekend, next week or
  a time you pick: it leaves the list, waits under Snoozed in the account menu,
  and comes back to the top, unread and with a notification. A new message
  brings it back early unless you choose otherwise. From the selection bar, a
  swipe, its details or a message notification; your other devices follow.
- Nudges for questions left open for three days: "Reply?" or "Follow up?" on the
  row, a few at a time, worked out on the phone. Dismiss one, or turn either
  kind off in Settings.
- Mute a conversation for a few hours, or until you turn it back on; it stays
  in the list.
- Swipe to archive (or delete, mark read/unread — Settings → Swipe actions),
  long-press to select, pin, mark unread, mute, delete, block or report spam
  (Spam & blocked lists who you've blocked). Deleted conversations wait in
  the Trash for 30 days with Restore, Delete forever and Empty Trash.

## Calls and notifications
- New call, above Start chat and on a long press of the app's icon: everyone you have an
  encrypted chat with, each with a voice and a video call button.
- Voice and video calls through Element Call (MatrixRTC), registered with
  Android's own call system (Telecom), so watches, cars and headsets can answer
  and hang up; a call screen laid out like Google Meet's, with reactions, raised
  hands, screen sharing and picture-in-picture.
- A full-screen incoming-call screen with Answer and Decline, "Calling…",
  "Call declined" and "No answer", and a missed-call notification with Call back,
  also when the phone only heard of the call after it stopped ringing.
- When a one-to-one call isn't answered: leave a voice message, or a video message
  after a video call.
- A notification when a call starts in a group.
- Conversation notifications with inline Reply and Mark as read, delivered by
  UnifiedPush, by Google Play services (encrypted, and without the message) or by
  periodic background sync; per-conversation mute; bubbles
  (let a conversation float over other apps, from the notification's bubble
  settings).
- Quiet hours on the days you choose: messages arrive and show without a sound,
  vibration or pop-up. People and groups you pick still alert you, and calls
  have a switch of their own.
- With several accounts, notifications and calls name the account and are
  answered by it; each account can be kept quiet, and has quiet hours of its own.
- A one-time code in a message has its own Copy button in the notification, which
  asks for your screen lock on a locked phone.
- "Message on Samtal" on the cards of contacts with a Matrix ID, in the phone's contacts app: opens
  your chat with them. Off until you turn on Settings → Show Samtal in your contacts.
- Share text, photos and files into Samtal from other apps, or select text
  anywhere and choose Send message.

## Account and security
- Link another device from Settings → Devices: Samtal shows a QR code, after your
  fingerprint, that signs the other device in and verifies it (on servers that
  support it).
- Sign in with your Matrix ID (`@you:example.org`), a bare server (`example.org`) or a URL — the
  server is found via `.well-known`. It is asked how it signs people in, and only that is
  offered: in the browser (OAuth or SSO), with a QR code or with a password.
- Give the recovery key along with signing in, and your earlier encrypted messages unlock right
  after. Password managers can fill the Matrix ID and the password, and the recovery key if they
  know Element Web's field for it.
- Several accounts (up to five) in one Samtal, each with its own data and keys:
  add one on the account page, switch there or by swiping the picture at the
  top, and choose whose conversation a share becomes. The page lists them all
  alike, each with its own profile, security and sign-out.
- New chat lists everyone your accounts share a room with and searches your servers' user
  directories by name. It opens the conversation you already have with someone, from the
  account that has it, and asks which account only when several would do.
- Sharing into Samtal has the same search, over your conversations and the people you have none
  with yet: picking one of those starts an encrypted chat once you tap Send. Forwarding searches
  your conversations.
- All accounts in one list, until you pick one of them: by time, a conversation that several of
  them are in marked with their pictures; search, Archived, Snoozed, Trash, message requests and the widget
  include every account, and a conversation says which one you write from. The
  account button shows all their pictures. A
  room that several of them are in is one row, read once it is read in one.
- In such a room your picture in the composer says who writes; tap it to write as
  another account. What you typed goes along, and Samtal remembers the choice. A message there
  notifies once, not once for each account.
  Labels, spaces and networks filter all of them at once; what a label hides
  or silences stays each account's own.
- Key backup with a recovery key, emoji verification of new devices,
  "Waiting for this message…" explanations for undecryptable messages, a
  device list with remote sign-out, and an encrypted on-device store.
- The recovery key's field can be filled by a password manager, Samtal tells an old
  key from a mistyped one, and while it waits to be verified it names the
  devices that were asked.
- Change the recovery key, or start over with a new identity when every device
  and the key are lost; Samtal says what that costs first. When someone else's
  identity changes, the conversation says so and what it means.
- App lock with fingerprint, face or screen lock: at once, after a minute or
  after an hour. Lock single conversations into a list of their own, choose what
  notifications say (name and message, name only, neither), block screenshots.
  With the lock on, Recents, the widget, bubbles, shortcuts and Android Auto
  show no conversations either; calls can still be answered. With several
  accounts the app lock is for all of them, and a conversation is locked for the
  account you locked it in.

## Look and feel
- Google Messages layout, light and dark themes, Messages-derived
  motion (screen transitions, springs, shared avatar, predictive back,
  collapsing Start chat button), two-pane layout on tablets and foldables,
  TalkBack labels and 200% font support.
- Samtal takes its colors from your phone's wallpaper, as Android's own apps do;
  turn off Settings → Wallpaper colors for Samtal's own plum palette.
- Switches, sending, reactions and selecting answer with Android's own touch
  feedback, times follow the phone's 12- or 24-hour setting, and the launch
  screen has the theme you chose in Samtal.
