# BasicContacts

A minimal **contacts manager** over `ContactsContract`, with vCard import/export, fully offline.

> Part of the [Basic Apps suite](../README.md). No `INTERNET` permission.

## Screenshots

| Contacts | New contact |
|---|---|
| <img src="docs/contacts-list.png" width="250" alt="Contact list"> | <img src="docs/new-contact.png" width="250" alt="New contact editor"> |

> Demo data, fictional 555-01xx contacts, captured on an emulator.

## Features

- **Contact list, detail, and edit** screens with photos
- Quick actions from a contact: call, text, email
- **vCard (`.vcf`) import & export** for portable, offline backups. Reads vCard 2.1 as well as 3.0 (quoted-printable text in any charset, as stock Android and many Chinese ROMs export it) and iCloud's grouped `item1.TEL` lines; an oversized photo is shrunk rather than failing the contact
- Add / edit / delete against the system contacts provider. A save changes only what you changed, in place: a number keeps its type (Mobile stays Mobile), and a contact merged from several accounts isn't duplicated onto one of them
- **Add-contact hand-off**: opens straight into a prefilled new-contact editor when another app sends an "add contact" intent with a number, name or email (e.g. BasicSms' "+" or the dialer's "add contact"), and tells that app when the contact is saved. A "view contact" link opens that contact

## Notable implementation

- Reads and writes directly through `ContactsContract` (no separate database to drift out of sync)
- Compose UI with a repository layer over the content provider

## Requirements

`minSdk 26`. Permissions: `READ_CONTACTS`, `WRITE_CONTACTS`.
