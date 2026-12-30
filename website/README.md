# Noctule website

Eep and Eeko act out every use of Noctule with real sounds. Nothing is a recording: each sound is made and
decoded by the SDK's own C++ modem (compiled to WebAssembly) and follows [the same format](../docs/WIRE_FORMAT.md).

## Run it

```sh
cd website
python3 -m http.server 8000   # then open http://localhost:8000
node --test test/core.test.mjs
```

There is nothing to install or build. The app download works only on the published site.

## Put it online

In the repository settings, set **Pages → Source** to **GitHub Actions**. Then run the **Publish website** workflow.
It also adds the newest APK from the **Build Noctule APK** workflow. GitHub keeps those for 90 days, so if it finds
none, run that workflow first.

## Files

| File | What it does |
|---|---|
| `js/places.js` | The use cases. To add one, write an object like the others and put it in the list at the end |
| `js/act.js` | Steps a use case is made of: say, send a sound, send a text with repeats |
| `js/stage.js`, `look.js`, `backdrops.js` | The stage, the bats and the scenery |
| `js/room.js` | A simulated room: volume, noise, echo and sounds that overlap |
| `js/speaker.js` | Lets people hear the sounds, moved down to where ears work |
| `js/wire.js` | Texts, tickets, calls and answers as bytes |
| `js/modem.js`, `modem.wasm.js` | The SDK's modem. Rebuild it with `modem/build.sh` after changing the C++ code (needs Emscripten) |
