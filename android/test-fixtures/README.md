# Synthetic fixtures

All addresses and invoice data here are invented. Never add real email, bank documents, credentials or personal password fields.

`synthetic.eml` exercises encoded headers, Unicode currency and multipart alternatives. The domain tests generate OOXML ZIP and malicious XML/paths in memory. Android tests generate three dummy account configurations and exercise Keystore encryption, account isolation, reservations and durable slot claims without logging in or sending email.

Still required for the runtime feasibility gate: full plain/encrypted/wrong-password/scanned PDF matrix, Standard/Agile encrypted DOCX/XLSX/PPTX, ZipCrypto/AES/mixed-entry ZIP, corruption/expansion/time limits and lower-memory measurements. Fixtures must be generated from synthetic content. These are not yet certified compatible.
