# Krypta: technical report

30 December 2026 · 4000MSNM S.R.L.

## Summary

Krypta is an end-to-end encrypted messaging app for Android that works with no central server, no accounts and no phone number. Phones find each other and talk directly over the internet. If the recipient is offline, the message waits, encrypted, on a node that cannot read it.

It is developed and operated by 4000MSNM S.R.L. It has been available to everyone on Google Play since 14 December 2026, and the current version is 1.9.1, accepted on 26 December. The source code is public, under the MIT or Apache-2.0 licence.

|  | Conventional messenger | Krypta |
| --- | --- | --- |
| Identity | Phone number or account | A key pair created on the phone; the public key is the address |
| User directory | On the company's server | Does not exist |
| Message route | Always through the server | Directly between phones; through a node only when needed |
| Background alerts | Google or Apple service | Its own channel with the node |
| What the server stores | Accounts and, depending on the service, contacts or backups | Encrypted envelopes in waiting, for 7 days at most |

Three limits matter when assessing it: it exists only for Android, its own protocol has not had an independent security review, and delivery with the app closed still fails on some phones. They are detailed below.

## What it offers users

Krypta covers the usual features of a conversation between two people. Adding someone only takes pasting their code or scanning their QR.

- **Messages:** text, photos, GIFs and stickers, voice notes, files of up to 8 MB, quoted replies and read receipts.
- **Calls:** encrypted voice and video.
- **Contact verification:** a 60-digit safety number, identical on both phones, or a QR scan.
- **Control:** contact blocking, chat deletion, and notifications that can hide the text or the name as well.
- **On-device protection:** lock with fingerprint, face or PIN, and system screenshots blocked inside the chat.
- **Backup:** a `.krbk` file encrypted with the user's passphrase. It holds the identity and the contacts, not the messages.

There are no groups, no multi-device use and no disappearing messages.

## Architecture

Each phone is a full node of a peer-to-peer (P2P) network built on go-libp2p. The infrastructure nodes help phones find each other, forward traffic when the network does not allow a direct path, and hold what could not be delivered.

![Krypta architecture: two phones and the node's four functions](informe-tecnico/architecture.en.svg)

A message travels as follows:

1. **Finding each other.** Each pair uses a secret only they know to compute a meeting point that changes every day. Both phones announce it and look it up in a distributed table (DHT). Nobody without the secret can compute it.
2. **Connecting.** The phones attempt a direct connection through their routers (*hole punching*). If that is not possible, traffic goes through the node's relay, still end-to-end encrypted.
3. **Delivering.** The receiver stores the message and then acknowledges it. Without that acknowledgement, the sender leaves the encrypted envelope in the mailbox.
4. **Alerting.** The node tells the phone it has mail over its own connection, with no content or sender. The phone collects it and confirms, and only then does the node delete it.
5. **Retrying.** If no route works, the message is marked as failed and retried automatically.

The phone accepts and opens connections only with its contacts and the configured nodes. A stranger who has a user's code therefore cannot connect to their phone to find out their IP address.

Calls use dedicated channels over the same network, without WebRTC. Voice uses Opus at 24 kbps, and video uses H.264 at 320×240 and about 250 kbps. If the network is saturated, video drops frames so that voice is not interrupted.

## Cryptography and protocol

Krypta uses standard algorithms and its own session protocol, published byte by byte in Spanish and English. Content has two independent layers: transport encryption, between each pair of machines, and end-to-end encryption, which only the two phones can open.

| Use | Algorithm |
| --- | --- |
| Identity | Ed25519 |
| Key agreement | X25519 |
| Key derivation | HKDF-SHA256 and HMAC-SHA256 |
| Content encryption | AES-256-GCM |
| Transport | Noise or TLS 1.3, from libp2p |
| Local database | SQLCipher, with its key protected by the Android Keystore |
| Backup | PBKDF2-HMAC-SHA256 (310,000 iterations) and AES-256-GCM |

### Identity and pair secret

The phone creates its key pair on first launch. The public key is embedded in the PeerID, which is the user's address. With the other person's PeerID, each phone computes the same shared secret, with no key server. The session keys, the daily meeting point and the mailbox labels are derived from it separately.

The only opening for an intermediary is to replace the PeerID while it is being shared. The safety number and the QR exist to detect that.

### Epoch-based double ratchet

This is our own variant of Signal's Double Ratchet, designed for a network with no prekey server. Each message proposes a new key, and the session moves to the next epoch as soon as both sides have the other's. Each message is encrypted with a single-use key, and if a phone loses its state, the session recovers without help from a server.

The design aims for forward secrecy: stealing today's keys should not allow yesterday's messages to be read. **It is deployed, but it is not presented as a guarantee.** The first epoch of each conversation does not have it, several edge cases have not been tested between two real phones, and nobody external has reviewed it.

### Sizes and calls

Messages are padded to fixed sizes, so a short text, a read receipt and a call signal are the same size on the network. Photos and files can still be told apart. Each call uses a new key, to which each phone contributes 32 random bytes.

### Versions

The current protocol version is 4. Each phone announces its version inside the encryption, and each capability is enabled per contact according to what both support. Different versions can therefore coexist while users update.

## Our own technology

What is specific to Krypta is the protocol and the way it combines known parts so that a messenger works without a central server or Google services. The encryption algorithms are not home-made.

| Own component | What it solves |
| --- | --- |
| Daily meeting point per pair | Replaces the central user directory |
| Epoch-based double ratchet | Renews keys without a prekey server and recovers broken sessions |
| Blind mailbox | Deferred delivery under opaque labels that change every week; the node's disk stores neither sender nor recipient |
| Alert channel (*wake*) | Alerts instantly without going through Google |
| Acknowledged delivery | A message counts as sent only if it was stored on the other phone or in the mailbox |
| Connection filtering and management | Limits who the phone connects to and prefers the direct path |
| Calls over libp2p | Voice and video without WebRTC or media servers |
| Infrastructure node | A single program with all four functions, which anyone can install |
| Staying alive on Android | Keeps receiving without Google, with measures against app freezing on Transsion phones |
| `.krbk` backup format | Moves the identity to another phone without a cloud |

The blind mailbox is used with contacts whose app already announces support for it. With older versions, the node stores the sender and recipient next to the encrypted envelope.

**From third parties:** go-libp2p (networking, DHT, relay, QUIC), the Go and Android cryptographic libraries, SQLCipher, Android Keystore, the phone's codecs, ZXing (QR) and Caddy (TLS on the nodes). HKDF is the only cryptographic primitive we implement ourselves, checked against the official RFC 5869 test vectors.

## What it protects and what it does not

Krypta protects content from everyone except the two endpoints. It does not hide metadata from the node operator, and that is the main limit of its model.

| Who | What they can see | What they cannot do |
| --- | --- | --- |
| Node operator | Which phones connect, from which IP and when; which pairs share a meeting point each day; the volume that goes through the relay | Read messages, or alter them unnoticed |
| Internet provider | That the user connects to a node or another phone, when, and how much traffic | Read the content |
| A contact | What is sent to them and, with a direct connection, the IP address | Read conversations with other people |
| A stranger with the PeerID | Whether the user is online | Connect to their phone or read anything |
| Someone who copies the phone's files | Encrypted data, with exceptions such as the identity if the Keystore fails | Open the history without the Keystore keys |

Other declared limits:

- **A single operator.** Both nodes belong to 4000MSNM S.R.L. The app allows others to be configured, but there are no independent operators in the default list today.
- **Compromised phone.** Nothing protects against software with full access to the device.
- **Identity theft.** Whoever steals an identity and acts with it can impersonate the owner's contacts to the owner. It cannot be revoked yet.
- **Quantum computing.** There is no post-quantum encryption. The design is written, not implemented.
- **Loss of the phone.** The backup does not include messages, so the history is lost.

## Infrastructure and technical base

The public network runs on two nodes in two countries with two providers: São Paulo (Vultr), the primary, and Dallas (InterServer), the backup. Phones connect to both. An automatic check tests the mailbox, the alert channel and the relay every 15 minutes.

The node logs contain no user identifiers, IP addresses or mailbox labels. The heavy work (encrypting, storing, processing audio and video) is done by the phones. No load test has been carried out yet.

| Component | Technology |
| --- | --- |
| App | Kotlin and Jetpack Compose, Android 11 and later |
| Networking on the phone | go-libp2p in Go, compiled as a native library; TCP, QUIC and secure WebSocket |
| Database | Room on SQLCipher |
| Node | A single Go program; Caddy for TLS on port 443 |
| Code size | About 25,000 lines of production code and 21,000 of tests |

The networking library is reproducible: the same commit gives exactly the same bytes, which makes it possible to check that it matches the published code. This has been verified on one machine, not across operating systems.

## Quality and open issues

All checks to date were done by the project itself. There is no independent security review.

- **Automated tests:** 603 Kotlin tests and the Go suites for the network library and the node, run on 30 December 2026 with no failures. They include random ratchet sequences with losses, reordering and clock skew.
- **Formal models:** three partial models in Tamarin, a protocol verification tool. They reproduce two already known flaws and verify that version 4 closes one of them. They do not cover the whole protocol.
- **Internal reviews:** six between September and December 2026, published with their findings and follow-up. The latest, AI-assisted, produced 21 findings; none lets a third party read messages, and almost all are fixed.
- **Public specification:** 16 properties and 16 known weaknesses, numbered so that a reviewer can check them.

Development uses AI assistance, declared in the public change history.

Four issues remain open:

1. **Delivery with the app closed.** On a TECNO phone, the system freezes the app in the background. Messages then arrive when it is opened, and a call may not ring; the mailbox keeps messages for 7 days. Version 1.9.1 fixes the cause that was found, but it still has to be measured over hours of use and tested on other brands.
2. **Tests between two phones.** Messaging, files and calls have been tested live. Several version 4 edge cases and recent fixes have only automated tests.
3. **Direct connection on mobile networks.** The share of connections that succeed directly, and the share that need the relay, has not been measured.
4. **Independent review.** The English specification, the models and the list of weaknesses are ready for it.

## Next technical steps

The first priority is to close the open issues, before adding features. After that, the planned lines of work are:

- **Less metadata:** add independent node operators and prevent the node from seeing which pairs look for each other.
- **Identity rotation and revocation:** designed, not implemented.
- **Hybrid post-quantum encryption with ML-KEM-768:** designed and measured. It will be implemented after an external review of the protocol.

No iPhone version is planned: iOS does not allow an app to keep its own connection open in the background, which would require redesigning the alerts.

## Public documentation

- [Source code](https://github.com/dasilvabalautaro/Krypta)
- [Protocol specification, in English](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/ESPECIFICACION-protocolo.en.md)
- [Security model, in Spanish](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/security-model.md)
- [Architecture, in Spanish](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/architecture.md)
- [Formal models, in Spanish](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/formal/README.md)
- [Latest internal review, in Spanish](https://github.com/dasilvabalautaro/Krypta/blob/main/docs/AUDITORIA-2026-12-18.md)

Contact: 4000MSNM S.R.L., info@4000msnm.com.
