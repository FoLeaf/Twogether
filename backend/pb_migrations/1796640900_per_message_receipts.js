migrate((app) => {
    const receipts = app.findCollectionByNameOrId('receipts');
    receipts.removeIndex('idx_couple_receipt_owner');
    receipts.addIndex('idx_couple_receipt_owner_message', true, 'owner,message', '');
    receipts.addIndex('idx_couple_receipt_updated', false, 'space,updated,id', '');
    app.save(receipts);
}, (app) => {
    const receipts = app.findCollectionByNameOrId('receipts');
    app.db().newQuery('DELETE FROM receipts WHERE id NOT IN (SELECT id FROM receipts candidate WHERE candidate.owner = receipts.owner ORDER BY cursor DESC, id DESC LIMIT 1)').execute();
    receipts.removeIndex('idx_couple_receipt_owner_message');
    receipts.removeIndex('idx_couple_receipt_updated');
    receipts.addIndex('idx_couple_receipt_owner', true, 'owner', '');
    app.save(receipts);
});
