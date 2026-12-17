package letters

import (
	"database/sql"
	"errors"

	"ganigeorgiev.com/pocketbase/dbx"
	"ganigeorgiev.com/pocketbase/pocketbase/core"
)

func deliver(app core.App, now int64) error {
	var ids []string
	err := app.DB().Select("id").From(queue).Where(dbx.NewExp("due <= {:now}", dbx.Params{"now": now})).
		OrderBy("due").Limit(100).Column(&ids)
	if err != nil {
		return err
	}
	var failures []error
	for _, id := range ids {
		// Re-read under the write transaction. A cancellation can win after the scan.
		err := app.RunInTransaction(func(tx core.App) error {
			return deliverOne(tx, id, now)
		})
		if err != nil {
			failures = append(failures, err)
		}
	}
	return errors.Join(failures...)
}

func deliverOne(tx core.App, id string, now int64) error {
	row, err := tx.FindRecordById(queue, id)
	if errors.Is(err, sql.ErrNoRows) {
		return nil
	}
	if err != nil {
		return err
	}
	if row.GetInt64("due") > now {
		return nil
	}
	member, err := tx.FindRecordById("members", row.GetString("owner"))
	if errors.Is(err, sql.ErrNoRows) {
		return tx.Delete(row)
	}
	if err != nil {
		return err
	}
	if member.GetString("space") != row.GetString("space") {
		return tx.Delete(row)
	}
	if _, err := tx.FindRecordById("messages", id); err == nil {
		return tx.Delete(row)
	} else if !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	messages, err := tx.FindCollectionByNameOrId("messages")
	if err != nil {
		return err
	}
	message := core.NewRecord(messages)
	message.Id = id
	message.Set("kind", "share")
	for _, field := range []string{"space", "owner", "body", "desktopTarget"} {
		message.Set(field, row.GetString(field))
	}
	if err := tx.Save(message); err != nil {
		return err
	}
	return tx.Delete(row)
}
