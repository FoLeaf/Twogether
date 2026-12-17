// PocketBase otherwise streams the original on failed or unsupported resize.
onFileDownloadRequest((e) => {
    const size = e.requestInfo().query.thumb;
    if (size) {
        if (e.thumbError || !e.servedName.startsWith(size + '_')) throw new BadRequestError('Thumbnail unavailable');
    }
    return e.next();
}, 'album');
