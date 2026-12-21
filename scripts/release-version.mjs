import { appendFileSync, readFileSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";

const VERSION_PATTERN = /^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$/;
const MAX_VERSION_CODE = 2_100_000_000;

function findAssignment(source, name, valuePattern) {
    const lines = [...source.matchAll(new RegExp(`^[ \\t]*${name}[ \\t]*=.*$`, "gm"))];
    if (lines.length !== 1) {
        throw new Error(`Expected exactly one ${name} assignment in app/build.gradle.kts.`);
    }
    const pattern = new RegExp(
        `^(?<prefix>[ \\t]*${name}[ \\t]*=[ \\t]*)(?<value>${valuePattern})(?<suffix>[ \\t]*(?://[^\\r\\n]*)?\\r?)$`,
        "m",
    );
    const match = source.match(pattern);
    if (!match) {
        throw new Error(`Expected a literal ${name} in app/build.gradle.kts.`);
    }
    return { pattern, value: match.groups.value };
}

export function bumpAndroidVersion(source, releaseType) {
    if (releaseType !== "minor" && releaseType !== "major") {
        throw new Error('Release type must be "minor" or "major".');
    }
    const version = findAssignment(
        source,
        "versionName",
        `"${VERSION_PATTERN.source.slice(1, -1)}"`,
    );
    const code = findAssignment(source, "versionCode", "(0|[1-9][0-9]*)");
    const currentVersion = version.value.slice(1, -1);
    const parts = VERSION_PATTERN.exec(currentVersion);
    if (!parts) throw new Error("The current app version must be a stable three-part version.");
    const [major, minor, patch] = parts.slice(1).map(Number);
    if (![major, minor, patch].every(Number.isSafeInteger)) {
        throw new Error("Version components must be safe non-negative integers.");
    }

    const currentCode = Number(code.value);
    const nextCode = currentCode + 1;
    if (!Number.isSafeInteger(currentCode) || currentCode < 1 || nextCode > MAX_VERSION_CODE) {
        throw new Error(`The next Android versionCode must be between 1 and ${MAX_VERSION_CODE}.`);
    }

    const nextParts = releaseType === "major" ? [major + 1, 0, 0] : [major, minor + 1, 0];
    if (!nextParts.every(Number.isSafeInteger)) {
        throw new Error("The next app version exceeds the safe integer limit.");
    }
    const nextVersion = nextParts.join(".");
    const updatedSource = source
        .replace(version.pattern, (_line, ...args) => {
            const { prefix, suffix } = args.at(-1);
            return `${prefix}"${nextVersion}"${suffix}`;
        })
        .replace(code.pattern, (_line, ...args) => {
            const { prefix, suffix } = args.at(-1);
            return `${prefix}${nextCode}${suffix}`;
        });
    return {
        source: updatedSource,
        previousVersion: currentVersion,
        version: nextVersion,
        versionCode: nextCode,
        tag: `v${nextVersion}`,
    };
}

function main() {
    const [releaseType, ...extraArgs] = process.argv.slice(2);
    if (!releaseType || extraArgs.length > 0) {
        throw new Error("Usage: node scripts/release-version.mjs minor|major");
    }
    const gradleFile = resolve("app/build.gradle.kts");
    const result = bumpAndroidVersion(readFileSync(gradleFile, "utf8"), releaseType);
    writeFileSync(gradleFile, result.source);
    if (process.env.GITHUB_OUTPUT) {
        appendFileSync(
            process.env.GITHUB_OUTPUT,
            `previous_version=${result.previousVersion}\nversion=${result.version}\nversion_code=${result.versionCode}\ntag=${result.tag}\n`,
        );
    }
    console.log(`Version ${result.previousVersion} -> ${result.version} (versionCode ${result.versionCode})`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
    try {
        main();
    } catch (error) {
        console.error(error.message);
        process.exitCode = 1;
    }
}
