package letters

import (
	"database/sql"
	"errors"
	"path/filepath"
	"testing"

	"ganigeorgiev.com/pocketbase/pocketbase"
	"ganigeorgiev.com/pocketbase/pocketbase/core"
	"ganigeorgiev.com/pocketbase/pocketbase/plugins/jsvm"
)

func TestDelivery(t *testing.T) {
	app := pocketbase.NewWithConfig(pocketbase.Config{DefaultDataDir: t.TempDir()})
	backend, err := filepath.Abs("../../..")
	if err != nil {
		t.Fatal(err)
	}
	Register(app)
	jsvm.MustRegister(app, jsvm.Config{
		HooksDir:      filepath.Join(backend, "pb_hooks"),
		MigrationsDir: filepath.Join(backend, "pb_migrations"),
	})
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	must(app.Bootstrap())
	t.Cleanup(func() { must(app.ClearBootstrap()) })
	must(app.RunAllMigrations())

	newRow := func(table string) *core.Record {
		t.Helper()
		c, err := app.FindCollectionByNameOrId(table)
		must(err)
		return core.NewRecord(c)
	}
	space := newRow("spaces")
	must(app.Save(space))
	owner := newRow("members")
	owner.SetEmail("sender@example.test")
	owner.SetPassword("temporary-test-password")
	owner.Set("displayName", "Sender")
	owner.Set("space", space.Id)
	must(app.Save(owner))
	enqueue := func(due int64) *core.Record {
		t.Helper()
		row := newRow(queue)
		row.Set("owner", owner.Id)
		row.Set("space", space.Id)
		row.Set("desktopTarget", "letter")
		row.Set("body", "Later")
		row.Set("due", due)
		must(app.Save(row))
		return row
	}
	absent := func(table, id string) {
		t.Helper()
		if _, err := app.FindRecordById(table, id); !errors.Is(err, sql.ErrNoRows) {
			t.Fatalf("expected no %s row, got %v", table, err)
		}
	}
	const now = 2000000000000
	scheduled, later, canceled := enqueue(now), enqueue(now+1), enqueue(now)
	must(app.Delete(canceled))
	must(app.RunInTransaction(func(tx core.App) error {
		return deliverOne(tx, canceled.Id, now)
	}))
	absent("messages", canceled.Id)

	// An aborted transaction must not expose a message or lose the queued letter.
	abort := errors.New("abort")
	err = app.RunInTransaction(func(tx core.App) error {
		if err := deliverOne(tx, scheduled.Id, now); err != nil {
			return err
		}
		return abort
	})
	if !errors.Is(err, abort) {
		t.Fatal(err)
	}
	absent("messages", scheduled.Id)
	_, err = app.FindRecordById(queue, scheduled.Id)
	must(err)
	must(deliver(app, now))
	must(deliver(app, now))
	absent(queue, scheduled.Id)
	absent("messages", later.Id)
	messages, err := app.FindAllRecords("messages")
	must(err)
	if len(messages) != 1 || messages[0].Id != scheduled.Id || messages[0].GetString("owner") != owner.Id {
		t.Fatal("expected exactly one message with the original id and sender")
	}

	other := newRow("spaces")
	must(app.Save(other))
	owner.Set("space", other.Id)
	must(app.Save(owner))
	must(deliver(app, now+1))
	absent(queue, later.Id)
	absent("messages", later.Id)
}
