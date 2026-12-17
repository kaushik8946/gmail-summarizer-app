# Digest email: proposed design (for review)

Status: **approved and implemented** (Q7: `mailto:` link; Q8: footer wording kept; Q9: attachment lines only for problems).
Based on: the digest sent on 2026-12-17 11:28 (29 emails), `core/digest/DigestRenderer.kt`, `Attention.kt` and `GmailTransport.kt`.

## 0. Decisions already made by you

| Question | Your answer |
|---|---|
| Top summary | Counter tiles |
| "In this digest" index line | Dropped |
| Amounts and Deadlines | Two boxes side by side |
| Unreadable-attachment note inside the email card | Yes |
| Accent colour | Green |
| Sender line | Name plus address |

## 1. What is wrong with the current email

| # | Observation in the sent digest | Effect |
|---|---|---|
| 1 | Overview is one long paragraph (about 10 lines) | Hard to scan; the two urgent items are buried in the last sentence |
| 2 | "Highlights" and "Action required" are plain bullet lists with equal weight | Urgent items do not stand out |
| 3 | "Action required" shows only a subject, for example "I want to connect" | No sender, no reason |
| 4 | The "Content caps trimmed 10 emails" note sits between the action list and the first category | A technical note interrupts the content |
| 5 | Every email is heading, bare sender link, paragraph, bullets, then `Amounts:` and `Deadlines:` as plain paragraphs | All cards look alike; money and dates do not stand out |
| 6 | The sender is a bare address that Gmail turns into a blue link | Looks clickable and is noisy |
| 7 | Category heading and email heading are close in size | Weak hierarchy |
| 8 | A grey rule between every email | Many lines, little structure |
| 9 | When the file is printed or saved as PDF, headings are stranded at the bottom of a page (pages 1 and 4 of your PDF: "Funds / Securities Balance" and "Master Google Cloud AI skills") | The title is separated from its text |
| 10 | The Angel One PDF is called "password-protected and unreadable" in the summary, but the app recorded no attachment problem and showed no "Needs attention" box | See section 3.2 |

## 2. Design goals

1. The top of the email answers in 5 seconds: how many emails, how many need action, anything wrong.
2. Urgent items are visually distinct from informational ones.
3. Every email follows the same predictable card layout.
4. Amounts and deadlines are easy to find.
5. It renders the same in Gmail (web and app), Outlook and Apple Mail, in light and dark mode, and prints cleanly.
6. Facts about attachments come from the app, not from the model.
7. It stays safe: everything is escaped, and there are no remote images, scripts, trackers or web fonts.

## 3. Layout

Width up to 640 px, centred, white card on a light grey page. Colours are in section 5.

```
┌──────────────────────────────────────────────────────────┐
│  GMAIL DIGEST                                              │
│  Thursday 17 Dec 2026 · 11:28 IST · last 24 hours          │
│  suryakaushik2003@gmail.com                                │
│                                                            │
│  ┌────────────┐ ┌────────────┐ ┌────────────┐             │
│  │     29     │ │      2     │ │      1     │             │
│  │   emails   │ │ need action│ │ need attn. │             │
│  └────────────┘ └────────────┘ └────────────┘             │
├──────────────────────────────────────────────────────────┤
│  OVERVIEW                                                  │
│  Two things need attention today: an unexpected UPI debit  │
│  of Rs.899.00 and an Angel One statement due 23 Dec. The   │
│  rest is routine.                                          │
├──────────────────────────────────────────────────────────┤
│  ┃ ACTION REQUIRED (2)            (red bar, tinted bg)     │
│  ┃ 1. You have done a UPI txn. Check details!             │
│  ┃    HDFC Bank <alerts@hdfcbank.bank.in> · Financial     │
│  ┃ 2. Register of Securities & Funds for week ended ...   │
│  ┃    Angel One <donotreply@angelone.in> · Financial      │
├──────────────────────────────────────────────────────────┤
│  HIGHLIGHTS                                                │
│  • Svatantra Microfin and Sillverton IPOs close 18 Dec     │
│  • Epic Games Terms of Service change from 21 Jan          │
├──────────────────────────────────────────────────────────┤
│  ┃ NEEDS ATTENTION (1)           (amber bar, tinted bg)    │
│  ┃ • "ROS_ROF_S50217015.pdf" is password-protected and    │
│  ┃   none of your saved passwords opened it.              │
├──────────────────────────────────────────────────────────┤
│  FINANCIAL                                  8 emails       │
│  ────────────────────────────────────────────────────     │
│  ┌──────────────────────────────────────────────────────┐ │
│  │ [ACTION]   (red pill, only when action_required)     │ │
│  │ You have done a UPI txn. Check details!   (bold)     │ │
│  │ HDFC Bank <alerts@hdfcbank.bank.in>      (grey)      │ │
│  │                                                      │ │
│  │ HDFC Bank alert that Rs.899.00 was debited from ...  │ │
│  │  • UPI transaction reference no. 338405671959        │ │
│  │  • If unauthorized, call 1800 258 6161               │ │
│  │                                                      │ │
│  │  ┌ AMOUNTS ───────────┐  ┌ DEADLINES ─────────────┐  │ │
│  │  │ Rs.899.00 debited  │  │ none stated             │  │ │
│  │  └────────────────────┘  └─────────────────────────┘  │ │
│  │                                                      │ │
│  │  📎 Attachment: ROS_ROF_S50217015.pdf                │ │
│  │     Not opened: none of your saved passwords worked  │ │
│  └──────────────────────────────────────────────────────┘ │
│  (next card ...)                                           │
├──────────────────────────────────────────────────────────┤
│  Generated on your device with your configured LLM.        │
│  Check the original emails for full details.               │
│  Content caps trimmed 10 emails.            (grey, small)  │
└──────────────────────────────────────────────────────────┘
```

### 3.1 Section rules

- **Header.** Small label, the date in words with the time zone, the window ("last 24 hours"), the account, and the three counter tiles. Counters come from `source.size`, the number of `action_required` entries, and `attention.problems.size`. The third tile is hidden when it is 0; the first two are always shown.
- **Overview.** Rendered as the model wrote it, in a slightly larger font. Nothing is cut or reworded by the app.
- **Action required.** Shown only when not empty. Each line: the subject, then a muted line with sender name, address and category. Repeats keep the existing "(N emails)" folding.
- **Highlights.** Plain bullets, shown only when not empty.
- **Needs attention.** Amber box, shown only when there are real problems. Uses the existing texts.
- **Category block.** Heading in capitals, the email count on the right, a rule below. Empty categories are not shown. "Uncategorized" is shown last when present.
- **Email card.**
  - Bordered card, 1 px light grey, 6 px radius, 12 px gap.
  - Optional red `ACTION` pill, then the subject in bold.
  - Sender as `Name <address>` in muted grey. If the sender has no name, the address alone.
  - Summary paragraph, then up to 4 key points.
  - **Amounts** and **Deadlines** boxes side by side; a box is dropped when its list is empty. If both are empty, no row. More than 3 entries become lines inside the box. On narrow screens the two boxes stack.
  - **Attachment line** (new): see 3.2.
  - Compact categories (`compact = true`) use a smaller card with no bullets, as today.
- **Footer.** Generated-on-device line, then the content-cap note in small grey.

### 3.2 Attachment line (answers Q4)

The app knows each attachment's result (`ExtractionStatus`), but the current email shows it only through the model's wording. In the 11:28 digest the app recorded no problem for the Angel One PDF, yet the summary said it "could not be read". The most likely cause is that the model repeated the email's own text about a password-protected file; I have not confirmed this, because saved digests are encrypted and I did not read the attachment.

So the card shows the app's own facts, one line per attachment, for emails that have attachments:

| Status | Line shown |
|---|---|
| Ok | (nothing is shown) |
| ProtectedNoCandidates | `Attachment: name.pdf. Not opened: no password profile is set` |
| PasswordNotFound | `Attachment: name.pdf. Not opened: none of your saved passwords worked` |
| UnsupportedEncryption, Corrupt, Empty, UnsupportedType, TooLarge, TimedOut, BudgetExceeded | `Attachment: name.pdf. Not read: <short reason>` |

Rules: at most 3 lines per card with "and N more" after that; file names are cut to 60 characters; only problems are listed. The line is printed by the app, so it does not depend on what the model says. The existing "Needs attention" box stays as the digest-wide list.

### 3.3 Sender name (answers Q6)

The app currently stores only the address (`InternetAddress.address`). To show `Name <address>`:

- Add `senderName: String = ""` to `MailHeader`, `ParsedMail` and the in-memory header cache, filled from `InternetAddress.personal`.
- It has a default, so saved digests and runs load unchanged and show the address only.
- It is **not** sent to the LLM, and it is **not** used for duplicate folding, the ignore list or anything else that uses `sender` today. Name and address are separate fields, so none of that logic changes.
- The name is cut to 80 characters, stripped of control characters and escaped. A name that equals the address is not repeated.

## 4. Items I added beyond your answers

1. **Attachment line per card** (3.2), written by the app.
2. **Inbox preview text** (preheader): a hidden first line such as "29 emails · 2 need action · 1 needs attention", so the inbox list is useful before opening.
3. **No split cards when printing or saving as PDF**: `page-break-inside: avoid` on cards and `page-break-after: avoid` on headings, which fixes the stranded headings in your PDF (best effort; some mail clients ignore it).
4. **Gmail size limit**: Gmail hides the end of any message above about 102 KB behind "View entire message". Inline-style HTML for 50 emails can get close. The renderer uses short repeated style tokens, and a test fails if a 50-email digest exceeds 90 KB.
5. **Time zone and window in the header** (for example "11:28 IST · last 24 hours"). Today the time has no zone.
6. **Phone layout**: fluid width, boxes stack, 16 px base text, 44 px minimum touch areas where there are links.
7. **Dark mode**: `color-scheme` hint plus colours that survive Gmail's forced inversion. The red and amber boxes keep a left bar and a text label, so the meaning does not depend on colour.
8. **Screen readers**: `lang="en"`, `role="presentation"` on layout tables, real headings (`h1` to `h3`) for navigation, and the plain-text part as the fallback.
9. **Plain-text part**: same order as the HTML, wrapped at 78 columns as the spec says (it is not wrapped today), with sender as `Name <address>`.
10. **Long content**: long words and URLs wrap (`word-break`), long subjects are not cut, and an email with no subject shows "(no subject)".
11. **Empty and edge cases**: no "Action required" box when there is none, no empty category, a digest with only "Uncategorized" still renders, and 0 emails never reaches the renderer (the run ends as "No new mail").
12. **Safe links**: the only links are `mailto:` for the sender address, built from the escaped address. No other links and no tracking. If you prefer, plain text without links is also possible (Gmail may still link addresses itself).

## 5. Visual style

| Item | Value |
|---|---|
| Font | `-apple-system, "Segoe UI", Roboto, Arial, sans-serif` (system fonts only) |
| Body text | 15 px / 1.5, `#1f2933` |
| Muted text | 13 px, `#5f6b76` |
| Category heading | 13 px, bold, capitals, letter-spacing 0.08em, `#0b5d4b` (green accent) |
| Subject | 16 px bold |
| Page / card background | `#f4f6f5` / `#ffffff` |
| Counter tiles | white on `#e8f3ef`, number 26 px bold green, label 12 px |
| Action | `#b3261e` on `#fdecea`, left bar 4 px |
| Needs attention | `#8a5a00` on `#fff4d6`, left bar 4 px |
| Amount / deadline boxes | `#f4f6f5`, label 11 px capitals |

All text/background pairs must reach 4.5:1 contrast; a test computes this from the palette.

## 6. Technical approach

- **Files.** `DigestRenderer.kt` (rewrite of the HTML and text builders), small additions in `Models.kt` (`senderName`), `GmailTransport.kt` (fill it), and `RunCoordinator.kt` (pass it through the unreadable-mail placeholder). The prompt, subject line, hashes, `DigestPayload` fields and history are unchanged.
- **Data.** The renderer uses fields it already has, plus `senderName` and the per-attachment status already kept in `source` (the renderer strips only the attachment text, not the status).
- **Compatibility.** Digests saved before this change keep their stored HTML and text. New digests use the new layout. "Send again" resends the stored message as it was.
- **Email-safe HTML.** Table layout with inline styles (works where `<style>` is dropped), one small `<style>` block only for print, dark-mode and narrow-screen rules (clients that drop it fall back to the inline look).
- **Safety.** Every dynamic value goes through `htmlEscape`, including the sender name, file names and the `mailto:` address. No remote images, scripts or trackers.
- **Tests (JVM).**
  1. Sections appear and disappear correctly (no actions, no problems, one category).
  2. Escaping: `<script>`, `<img onerror>`, quotes in sender name, file name and subject stay inert (extends the existing test).
  3. Counters and category counts are right.
  4. Attachment lines match each `ExtractionStatus`.
  5. Sender name: with name, without name, name equal to address, control characters.
  6. Plain text: order, 78-column wrap, same content as the HTML.
  7. Size: 50 emails stay under 90 KB.
  8. Contrast ratios of the palette.
  9. Old payloads without `senderName` still decode.
- **Visual check.** I render a synthetic sample to HTML and a PDF screenshot (light and dark) and show you before merging. Nothing is sent unless you ask, and only to your own address.
- **Standard check.** `assembleDebug`, `testDebugUnitTest`, `lintDebug`.

## 7. Not in this change

- How emails are summarized, categorized, capped or batched, and the LLM prompt.
- The subject line format.
- Images, logos, or links to the original emails (a Gmail link needs the account index and can open the wrong account).
- The in-app digest screen (it uses native Compose, not this HTML).

## 8. Remaining questions (small, defaults chosen)

- **Q7. Links.** Make the sender address a `mailto:` link (default), or plain text only?
- **Q8. Footer wording.** Keep "Generated on device using your configured LLM. Review original emails for full details." (default)?
- **Q9. Attachment "read" line.** Decided: only problems are listed; files that were read are not mentioned.

If you approve as written, I will use the defaults above.
