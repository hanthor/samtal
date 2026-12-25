# RFC 0007: Send in your contacts

**Status:** Built (step 1, issue #159); steps 2 and 3 are not · **Size:** M · **Needs:** nothing new to start; has to change before Send targets Android 18 (see How)

The app has since been renamed: where this text says "Send" for something people
see, the app says "Samtal" (**Show Samtal in your contacts**, **Message on
Samtal**, and the account's name).

## The problem
A contact can hold a Matrix ID since [#178](https://github.com/hanthor/send-android/pull/178):
"Add to contacts" saves it as a chat address, and tapping that opens Send. But
it is a plain field named "Matrix". The contacts app decides how to show it, or
whether to. With WhatsApp, the contact card has rows of the app's own, with its
icon and "Message …" on them. People look for Send in the same place and don't
find it.

## What Send would do
- Settings has a new switch, **Show Send in your contacts**, off by default.
  Turning it on asks for access to contacts; saying no leaves it off.
- With it on, a contact that has a Matrix ID gets the row **Message on Send** in
  the contacts app. Tapping it opens your direct chat with that person. If there
  is none, New chat opens with them filled in, and nothing is sent or created
  until you go on from there.
- Only people whose Matrix ID you already have in a contact get the row. Send
  doesn't add the people in your chats to your contacts.
- When you remove the Matrix ID from the contact, the row goes the next time
  Send looks at your contacts.
- Turning the switch off, or signing out of your last account, takes all the
  rows away. Your contacts and their Matrix IDs stay as they are.
- With the switch off everything works as today: "Add to contacts" goes through
  the contacts app and needs no permission.

## How
**The pieces.** All of them are Android's own; no library is needed.

- An `AccountManager` authenticator with an account type of Send's own. There is
  nothing to sign in to: it exists because rows in contacts belong to an
  account. No Matrix token, password or other secret goes into `AccountManager`.
  Choosing Send under "Add account" in the phone's settings opens the switch.
- A sync adapter for `com.android.contacts` with that account type, declared
  with `supportsUploading="false"` and `isAlwaysSyncable="true"`. It talks to no
  server. The contacts app finds Send's `CONTACTS_STRUCTURE` file through it,
  and that file declares the MIME type of the row, for example
  `vnd.android.cursor.item/vnd.io.github.hanthor.samtal.message`, its icon and its two
  lines of text. It has no `EditSchema`, so Send's part can't be edited there.
- One raw contact per person, owned by Send's account: the Matrix ID as its
  `SOURCE_ID`, and one data row of that type with the Matrix ID in `DATA1` and
  the texts to show in `DATA2` and `DATA3`. It has no chat address field of its
  own. It repeats the name of the raw contact it belongs to, because Android's
  guide warns that joining may go wrong without a name; the name is read from
  that raw contact, not from the joined contact, so that Send never copies its
  own copy.
- An intent filter for `ACTION_VIEW` with the MIME type. Send reads the row it is
  given, takes only one of its own type and account, and checks the Matrix ID as
  it does for links. Any app can send such an intent, so it only ever opens a
  screen. App lock and locked conversations apply as everywhere.

**Joining it to the contact.** Android joins raw contacts by itself when names,
phone numbers, email addresses or nicknames match, which is a guess. Send knows
which raw contact has the Matrix ID, so it says so: an `AggregationExceptions`
entry of `TYPE_KEEP_TOGETHER` for that raw contact and Send's own, in the same
batch that adds Send's. This changes no field of the person's contact.

**Finding who gets a row.** `PhoneContacts` does it already, and also has to
return which raw contact the Matrix ID is in. If an ID is in several contacts,
the row goes to the one that `PhoneContacts` picks today. Matrix links saved as
a website count, as they do now.

**Not reading its own rows.** Were Send's rows a source, they would keep
themselves alive after the person's Matrix field is gone. Two things prevent it:

- `PhoneContacts` asks only for website and chat address fields, and Send's raw
  contacts have neither;
- it also leaves out Send's account type. The condition has to keep rows
  *without* an account type (`account_type IS NULL OR account_type != ?`), or
  contacts kept only on the phone would drop out.

Each pass then compares what `PhoneContacts` found with the raw contacts Send
owns, adds what is missing and deletes what has no source any more. It runs when
Send comes to the front, where contacts are read again already, and when Android
runs the sync adapter. Send writes as a sync adapter
(`CALLER_IS_SYNCADAPTER`): otherwise a deleted raw contact is only marked as
deleted and stays in the database.

**Several accounts.** Send holds up to five (`MAX_ACCOUNTS`), but gets one
account in the phone's settings, named "Send". A tap opens the direct chat in
the account Send shows at the moment; if that has none with this person, in the
first other account that has one, and Send switches to it; otherwise New chat in
the account shown. One phone account per Matrix account would settle this
without a rule, but it would put up to five equal rows on one contact, list your
Matrix IDs in the phone's settings, and show other apps which of them belong
together.

**Cleaning up.** Send deletes its raw contacts and then removes its account with
`removeAccountExplicitly`. Android's contacts storage also deletes what belonged
to a removed account, and only that, but it compares the accounts with those it
saw last: one added and removed before it looked leaves its raw contacts behind.

- That happens when the switch is turned off and when the last account is signed
  out. Signing out of one of several changes nothing.
- If someone removes Send's account in the phone's settings, the switch is off
  the next time Send starts; it doesn't come back by itself.
- If access to contacts is taken back, Send can't write rows any more, but it
  needs no permission to remove its own account; Android then deletes the rows.
  It does so the next time it runs, turns the switch off and says why. Until
  then the old rows stay.
- Uninstalling Send removes the account too, as its type is gone.

**Android is moving away from this.** Google
[announced](https://developer.android.com/blog/posts/reliable-way-to-add-and-edit-contacts-android)
in October 2026 that `WRITE_CONTACTS` stops working for apps that *target* the
next Android version, due in 2027. Its replacement, `MANAGE_CONTACTS`, isn't
meant for messaging apps. They are told to use
[People Directory](https://developer.android.com/identity/providers/people-directory)
instead, new in Android 17 QPR2 (API 37.2). Send targets 37 and supports phones
from Android 14 (34), so the design here works for now and reaches phones that
People Directory doesn't. But it has an end: Send can't target Android 18 with
the switch in it as described. See Alternatives and Open questions.

### What was checked
Read, not tried, in December 2026:

- in AOSP's contacts storage (`ContactsProvider2`, `ContactAggregator2`): that
  removing an account deletes its raw contacts and no others, that a contact
  with other raw contacts stays, how `TYPE_KEEP_TOGETHER` joins, what
  `CALLER_IS_SYNCADAPTER` does to deleting, and that data can be filtered by
  account type;
- in AOSP's `AccountManagerService`: that an app may add and remove accounts of
  its own type without a permission, who sees them, and that they go when their
  authenticator does;
- in AOSP's Contacts app: that it reads `CONTACTS_STRUCTURE` from the sync
  adapter's service, treats an account without `EditSchema` as read-only, and
  opens an unknown row with `ACTION_VIEW`, the row's address and its MIME type;
- in Android's documentation: the Contacts Provider and sync adapter guides, the
  announcement above, and the People Directory guides and reference.

Not checked: any of it on a phone or an emulator; what Google Contacts and other
makers' contacts apps do with the row, as neither is AOSP's app; how a backup or
a move to a new phone treats Send's raw contacts.

## Privacy and safety
- **Nothing leaves the phone.** Send doesn't upload the address book, and looks
  nobody up by phone number or email address, through an identity server or
  otherwise.
- **Other apps** with access to contacts can already read a Matrix ID in a
  contact. With the switch on they also see Send's rows, and so that Send is
  installed and who in your contacts has a Matrix ID. While Send may write
  contacts, Android shows its account to them as well. That is why the account
  is named "Send" and not after your Matrix ID.
- **In the phone's settings** Send appears under the accounts, for anyone who
  has the unlocked phone.
- **More power than it needs.** `WRITE_CONTACTS` allows changing every contact.
  Send asks for it (and for `READ_CONTACTS`, if it is missing) only when the
  switch is turned on, and writes only raw contacts of its own account and the
  entries that join them.
- **PRIVACY.md** has to change in the pull request that builds this: the
  **Contacts** paragraph under "Permissions" (when contacts are read, that Send
  now writes, and that what it finds no longer stays in memory only), "What
  stays on your device" (the rows and the account, and who can read them), its
  "Sign out" entry (the rows go with the last account), and the date.

## Testing
- **Unit tests (Robolectric), with a stand-in for the contacts storage** as
  `ContactsAndKeyboardTest` has: which rows a pass adds and deletes; that every
  write names Send's account or joins one of its raw contacts; that Send's own
  rows are no source, and contacts without an account are; that the switch is
  off at first and asks only when turned on; turning it off, signing out of one
  and of the last account, and losing the permission; which account a tap opens;
  that a tap with another app's row or a broken ID does nothing. They can't show
  that Android joins and deletes as described, because the storage isn't real.
- **An emulator** has the real contacts storage and accounts: that the raw
  contacts are joined to the right contact, that removing the account removes
  only them, that the person's fields are the same before and after, and that
  the intent opens the chat. Its contacts app can show the row as that one app
  draws it.
- **A real phone**: whether Google Contacts, and another maker's app such as
  Samsung's, show the row, its text and icon, and open it; that linking,
  separating and editing contacts there does no harm; and a contact synced with
  Google.

## Build order
Each is one pull request.

1. The authenticator, the sync adapter and **Message on Send** behind the
   switch, off by default, with clean-up, unit tests and the changes to
   `PRIVACY.md`.
2. **Voice call** and **Video call** rows.
3. An offer to replace the matrix.to website fields that older versions of Send
   saved with a Matrix ID, only with the person's consent.

Before Send targets Android 18, a further one has to move the rows to People
Directory or take the switch out, and remove what Send had written.

## Not included
- Contacts for everyone in your chats, or their pictures and names from Matrix.
- Finding people by phone number or email address.
- Voice and video call rows in the first step.
- Any change to contacts that Send doesn't own, except the offer in step 3.

## Alternatives
- **Only the chat address field**, as #178 left it. It needs no permission and
  stays, for everyone who leaves the switch off. But chat addresses with a name
  of their own are up to the contacts app: it may show them differently or not
  at all, and the row never says "Message on Send".
- **Put the row in through the insert intent**, without an account and sync
  adapter. The contacts app does the saving, so no permission is needed. But the
  row would belong to the person's own account, where nothing describes it to
  the contacts app and Send couldn't take it away again. Android's announcement
  also says that its new editor ignores types that aren't standard.
- **People Directory from the start.** Send would answer the system's questions
  instead of writing into contacts: no `WRITE_CONTACTS`, nothing to clean up,
  and it is what Google asks for. Not chosen as the first step because it needs
  Android 17 QPR2, and because a contacts app can ask it by phone number, email
  address, or a key it got from Send before, but not by Matrix ID. A contact
  with only a Matrix ID would then have no row. For the others Send could look
  up on the phone which contact has the number and a Matrix ID, without any
  server. Which contacts apps use it already wasn't found out.
- **One phone account per Matrix account**: see How.
- **Doing nothing.** Costs nothing and asks for no permission, but leaves the
  second half of issue #159 undone.

## Open questions
- Do Google Contacts and Samsung's app show the row at all? Worth trying with a
  small test app first, as everything else rests on it.
- Does Google Play ask for a declaration for `WRITE_CONTACTS` in the meantime?

Settled when step 1 was built:

- *Is the first step still worth building, knowing that it has to be replaced
  before Send targets Android 18?* Yes: it is off by default, can be removed
  completely, and serves every Android version Send supports.
- *How to remember that someone separated Send's part from a contact by hand?*
  No list is needed. The entry that joins the two is written only together with
  Send's raw contact. Send keeps the raw contact it was joined to in a `SYNC`
  column and doesn't write the entry again while that is the same. When the
  Matrix ID moves to another raw contact, Send's is deleted and made anew, since
  one joined to both would make one contact of two.
