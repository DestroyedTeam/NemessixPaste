#!/usr/bin/env node

const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const FULL_RELEASE_VERSION_PATTERN = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)\.([1-9]\d*)$/;

function parseReleaseVersion(rawReleaseVersion) {
    if (typeof rawReleaseVersion !== 'string' || rawReleaseVersion.length === 0) {
        throw new Error('Missing required RELEASE_VERSION (expected x.y.z.<git-count>).');
    }

    if (rawReleaseVersion !== rawReleaseVersion.trim()) {
        throw new Error('RELEASE_VERSION must not contain leading or trailing whitespace.');
    }

    if (/^refs\/heads\//.test(rawReleaseVersion) || /^refs\/pull\//.test(rawReleaseVersion)) {
        throw new Error(`RELEASE_VERSION must be a full release version, not a branch ref: ${rawReleaseVersion}`);
    }

    if (/^refs\//.test(rawReleaseVersion)) {
        throw new Error(`RELEASE_VERSION must be x.y.z.<git-count>, not a git ref: ${rawReleaseVersion}`);
    }

    const match = FULL_RELEASE_VERSION_PATTERN.exec(rawReleaseVersion);
    if (!match) {
        throw new Error(`Invalid RELEASE_VERSION: ${rawReleaseVersion} (expected x.y.z.<git-count> with a positive git count).`);
    }

    return {
        releaseVersion: rawReleaseVersion,
        version: `${match[1]}.${match[2]}.${match[3]}`,
        revision: match[4],
    };
}

async function validateAndUpdateVersion() {
    const args = process.argv.slice(2);
    const checkOnly = args.length === 1 && args[0] === '--check-only';
    if (args.length > 0 && !checkOnly) {
        throw new Error(`Unknown arguments: ${args.join(' ')}`);
    }

    const { releaseVersion, version, revision } = parseReleaseVersion(process.env.RELEASE_VERSION);
    const repositoryRoot = path.join(__dirname, '../..');
    const gitRevision = execFileSync('git', ['rev-list', '--count', 'HEAD'], {
        cwd: repositoryRoot,
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'pipe'],
    }).trim();
    if (!/^[1-9]\d*$/.test(gitRevision)) {
        throw new Error(`Unable to determine a valid git revision count: ${gitRevision || '<empty>'}.`);
    }
    if (revision !== gitRevision) {
        throw new Error(`Release revision ${revision} does not match git revision count ${gitRevision}.`);
    }

    // Read the properties file
    const propertiesPath = path.join(__dirname, '../../app/src/desktopMain/resources/nemessixpaste-version.properties');
    console.log('Reading properties file:', propertiesPath);
    const propertiesContent = await fs.promises.readFile(propertiesPath, 'utf8');
    const propertiesVersionMatch = propertiesContent.match(/^version=([^\r\n]+)/m);
    if (!propertiesVersionMatch) {
        throw new Error('Version not found in properties file.');
    }

    const propertiesVersion = propertiesVersionMatch[1];
    if (!/^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/.test(propertiesVersion)) {
        throw new Error(`Invalid version in properties file: ${propertiesVersion}.`);
    }

    if (version !== propertiesVersion) {
        throw new Error(`Release version ${version} does not match properties version ${propertiesVersion}.`);
    }

    console.log(`Release version ${releaseVersion} is valid.`);
    if (checkOnly) {
        return;
    }

    const envPath = process.env.GITHUB_ENV;
    if (typeof envPath !== 'string' || envPath.length === 0) {
        throw new Error('GITHUB_ENV is required when not running with --check-only.');
    }

    await fs.promises.appendFile(
        envPath,
        `VERSION=${version}\nREVISION=${revision}\nRELEASE_VERSION=${releaseVersion}\n`,
        'utf8',
    );
}

if (require.main === module) {
    validateAndUpdateVersion().catch(err => {
        console.error(`Release version validation failed: ${err.message}`);
        process.exit(1);
    });
}

module.exports = {
    parseReleaseVersion,
    validateAndUpdateVersion,
};
