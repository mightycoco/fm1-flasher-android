import assert from "node:assert/strict";
import test from "node:test";
import { bumpAndroidVersion } from "./release-version.mjs";

const source = `android {
    defaultConfig {
        versionCode = 12
        versionName = "1.4.7"
    }
}
`;

test("minor release resets patch and increments versionCode", () => {
    const result = bumpAndroidVersion(source, "minor");
    assert.equal(result.previousVersion, "1.4.7");
    assert.equal(result.version, "1.5.0");
    assert.equal(result.versionCode, 13);
    assert.equal(result.tag, "v1.5.0");
    assert.match(result.source, /versionCode = 13/);
    assert.match(result.source, /versionName = "1\.5\.0"\r?\n/);
});

test("major release resets minor and patch", () => {
    const result = bumpAndroidVersion(source, "major");
    assert.equal(result.version, "2.0.0");
});

test("rejects unsupported release types and non-literal versions", () => {
    assert.throws(() => bumpAndroidVersion(source, "patch"), /minor.*major/);
    assert.throws(
        () => bumpAndroidVersion(source.replace('versionName = "1.4.7"', 'versionName = providers.gradleProperty("version")'), "minor"),
        /literal versionName/
    );
});

test("rejects Android version codes beyond the supported maximum", () => {
    assert.throws(
        () => bumpAndroidVersion(source.replace("versionCode = 12", "versionCode = 2100000000"), "minor"),
        /versionCode/
    );
});
