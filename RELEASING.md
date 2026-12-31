# Making a release

One tag publishes a version everywhere:

| What | Where |
|---|---|
| Kotlin library | [Maven Central](https://central.sonatype.com/artifact/io.github.aman0-007/noctule-android) |
| Flutter package | [pub.dev](https://pub.dev/packages/noctule) |
| React Native package | [npm](https://www.npmjs.com/package/react-native-noctule) |
| Kotlin library again, for those who use it from there | [JitPack](https://jitpack.io/#aman0-007/noctule) |
| Notes from `CHANGELOG.md` | [GitHub releases](https://github.com/aman0-007/noctule/releases) |

A published version can never be changed or replaced. If something is wrong with it, publish the next one.

## Every time

1. Search for the old version number, and change it everywhere: `gradle.properties`, both packages, both apps, the
   guides and `website/js/snippets.js`.
2. Write what changed in `CHANGELOG.md` (`## v0.3.0`) and `flutter/CHANGELOG.md` (`## 0.3.0`).
3. Push this to a branch such as `release-v0.3.0`, and wait until its tests are green.
4. Create the release on GitHub with the tag `v0.3.0`, on that branch.
5. When **Publish** is done, merge the branch into `main`. The app is then built again and put on the website.

If a step of **Publish** fails, fix the cause and run the failed jobs again. What is already published is skipped.

## Once: Maven Central

**The signing key.** Maven Central takes only signed files. In a terminal (on Windows, in Git Bash):

```sh
gpg --quick-gen-key "aman0-007" rsa4096 sign never     # asks for a new password
gpg --list-keys "aman0-007"                            # shows the long id of the key
gpg --keyserver keyserver.ubuntu.com --send-keys THE_LONG_ID
gpg --armor --export-secret-keys THE_LONG_ID > noctule-key.asc
```

Keep `noctule-key.asc` and its password somewhere safe, and never in this repository.

**The upload token.** On [central.sonatype.com/account](https://central.sonatype.com/account), choose **Generate User
Token**. It shows a username and a password once.

**The secrets.** In the repository on GitHub, under **Settings → Secrets and variables → Actions**, add:

| Name | Value |
|---|---|
| `SIGNING_KEY` | Everything in `noctule-key.asc`, with the lines that start with `-----` |
| `SIGNING_PASSWORD` | The password of that key |
| `MAVEN_CENTRAL_USERNAME` | The username from the token |
| `MAVEN_CENTRAL_PASSWORD` | The password from the token |

## Once: the app

Android installs an update only if it has the same signature as the app on the phone. In an empty folder, make the
app's key. It asks for a new password a few times; use the same one everywhere:

```sh
openssl req -x509 -newkey rsa:4096 -days 10000 -subj "/CN=Noctule" -keyout key.pem -out certificate.pem
openssl pkcs12 -export -name noctule -inkey key.pem -in certificate.pem -out noctule-app-key.p12
base64 -w0 noctule-app-key.p12 > noctule-app-key.txt
```

Add two secrets, in the same place as above:

| Name | Value |
|---|---|
| `APP_SIGNING_KEY` | Everything in `noctule-app-key.txt` |
| `APP_SIGNING_PASSWORD` | The password |

Keep `noctule-app-key.p12` and its password somewhere safe, and delete the other files. If they are lost, nobody can
update the app without uninstalling it first.

## Once: npm and pub.dev

Both take the very first version only from a person. Do this after that version is on Maven Central, because the
packages need it:

```sh
git clone --branch v0.2.1 https://github.com/aman0-007/noctule
cd noctule/react-native
npm login
npm publish --access public
cd ../flutter
flutter pub publish
```

From then on GitHub publishes them, without a password. Allow it on both sites:

- **pub.dev:** on the package's **Admin** page, under **Automated publishing**, enable GitHub Actions with the
  repository `aman0-007/noctule` and the tag pattern `v{{version}}`.
- **npm:** in the package's **Settings**, under **Trusted publishing**, choose GitHub Actions with the user `aman0-007`,
  the repository `noctule`, the workflow `publish.yml`, and allow **npm publish**. npm forgets this if nothing is
  published within two days, so do it just before the second release.
