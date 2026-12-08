# Aura

A wake-up alarm that reads you your affirmations in a calm voice over soft music, shows each line
as it is read, and stops once you say (or type, or tap) them back.

- **Tier 1** – 50 built-in lines, your own lines (type, speak or a photo), four offline AI voices
  (Kokoro), five music loops, stop by voice / typing / button, emergency stop (hold, master PIN,
  auto-stop), glass design.
- **Tier 2** – record lines in your own voice; Aura plays them over the music you pick.

Install: open the latest release on your phone and download **Aura.apk**.

Built by GitHub Actions (`.github/workflows/build.yml`). The voice engine and model are downloaded
at build time by `ci/fetch-voice.sh` and checked against fixed hashes. `tools/` holds the scripts
that made the built-in voice clips and the music.
