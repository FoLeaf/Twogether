function latest(event) {
    if (event.auth.getBool('mustChange') ||
        (!event.auth.getString('space') && !event.auth.getString('pairingStage'))) throw new ForbiddenError();
    const path = $os.getenv('TWOGETHER_OTA_MANIFEST');
    if (!path) return null;
    let release;
    try {
        release = JSON.parse(toString($os.readFile(path))).release;
    } catch (error) {
        throw new ApiError(503, 'Update information unavailable', error);
    }
    if (release === null) return null;
    if (!release || !Number.isSafeInteger(release.versionCode) || release.versionCode <= 0 ||
        typeof release.versionName !== 'string' || !release.versionName ||
        !Number.isSafeInteger(release.sizeBytes) || release.sizeBytes <= 0 ||
        typeof release.sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(release.sha256) ||
        typeof release.notes !== 'string') {
        throw new ApiError(503, 'Invalid update information');
    }
    return {
        versionCode: release.versionCode,
        versionName: release.versionName,
        sizeBytes: release.sizeBytes,
        sha256: release.sha256,
        notes: release.notes,
    };
}

module.exports = { latest };
