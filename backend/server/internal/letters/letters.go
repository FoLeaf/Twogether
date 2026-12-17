// Package letters owns the sender's private queue and delivery into shared chat.
package letters

import (
	"database/sql"
	"errors"
	"math"
	"net/http"
	"regexp"
	"strings"
	"time"
	"unicode"

	"ganigeorgiev.com/pocketbase/dbx"
	"ganigeorgiev.com/pocketbase/pocketbase/apis"
	"ganigeorgiev.com/pocketbase/pocketbase/core"
)

const queue = "widget_letters"

var validID = regexp.MustCompile("^[a-z0-9]{15}$")

func Register(app core.App) {
	app.Store().Set("twogether.go.letters", true)
	app.OnServe().BindFunc(func(e *core.ServeEvent) error {
		group := e.Router.Group("/api/couple/letters")
		group.Bind(apis.RequireAuth("members"))
		group.BindFunc(func(r *core.RequestEvent) error {
			if r.Auth.GetString("space") == "" || r.Auth.GetBool("mustChange") {
				return apis.NewForbiddenError("", nil)
			}
			return r.Next()
		})
		group.GET("", list)
		group.PUT("/{id}", schedule)
		group.DELETE("/{id}", cancel)
		return e.Next()
	})
	app.Cron().MustAdd(queue, "* * * * *", func() {
		if err := deliver(app, time.Now().UnixMilli()); err != nil {
			app.Logger().Error("Letter delivery failed", "error", err)
		}
	})
}

func own(e *core.RequestEvent) dbx.HashExp {
	return dbx.HashExp{"owner": e.Auth.Id, "space": e.Auth.GetString("space")}
}

func list(e *core.RequestEvent) error {
	rows := []*core.Record{}
	if err := e.App.RecordQuery(queue).AndWhere(own(e)).OrderBy("due").All(&rows); err != nil {
		return err
	}
	return e.JSON(http.StatusOK, map[string]any{"items": rows})
}

// Match String.trim() and the UTF-16 length check in widget.js, including emoji.
func normalizeBody(raw string) string {
	units := 0
	for _, r := range raw {
		units++
		if r > 0xffff {
			units++
		}
		if units > 240 {
			return ""
		}
	}
	return strings.TrimFunc(raw, func(r rune) bool {
		return r == '\ufeff' || (r != '\u0085' && unicode.IsSpace(r))
	})
}

func schedule(e *core.RequestEvent) error {
	info, err := e.RequestInfo()
	if err != nil {
		return apis.NewBadRequestError("Invalid letter.", nil)
	}
	id := e.Request.PathValue("id")
	raw, _ := info.Body["body"].(string)
	body := normalizeBody(raw)
	target, ok := info.Body["desktopTarget"].(string)
	number, numeric := info.Body["due"].(float64)
	if !validID.MatchString(id) || body == "" || !ok || target == "hug" ||
		!numeric || math.Trunc(number) != number || math.Abs(number) > 9007199254740991 {
		return apis.NewBadRequestError("Invalid letter.", nil)
	}
	due := int64(number)
	owner, space := e.Auth.Id, e.Auth.GetString("space")
	err = e.App.RunInTransaction(func(tx core.App) error {
		existing, err := tx.FindRecordById(queue, id)
		if err == nil {
			if existing.GetString("owner") == owner && existing.GetString("space") == space &&
				existing.GetString("body") == body && existing.GetInt64("due") == due &&
				existing.GetString("desktopTarget") == target {
				return nil
			}
			return apis.NewBadRequestError("Letter already scheduled.", nil)
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if due <= time.Now().UnixMilli() || due > 4102444800000 {
			return apis.NewBadRequestError("Invalid delivery time.", nil)
		}
		if _, err := tx.FindRecordById("messages", id); err == nil {
			return apis.NewBadRequestError("Invalid delivery time.", nil)
		} else if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if err := validateTarget(tx, space, target); err != nil {
			return err
		}
		collection, err := tx.FindCollectionByNameOrId(queue)
		if err != nil {
			return err
		}
		row := core.NewRecord(collection)
		row.Id = id
		row.Set("owner", owner)
		row.Set("space", space)
		row.Set("body", body)
		row.Set("due", due)
		row.Set("desktopTarget", target)
		return tx.Save(row)
	})
	if err != nil {
		return err
	}
	return e.NoContent(http.StatusNoContent)
}

func validateTarget(app core.App, space, target string) error {
	if target == "letter" {
		return nil
	}
	kind, id, _ := strings.Cut(target, ":")
	if !validID.MatchString(id) || (kind != "event" && kind != "date") {
		return apis.NewBadRequestError("Invalid desktop target.", nil)
	}
	table := "shared_events"
	if kind == "date" {
		table = "dates"
	}
	row, err := app.FindRecordById(table, id)
	if errors.Is(err, sql.ErrNoRows) {
		return apis.NewNotFoundError("", nil)
	}
	if err != nil {
		return err
	}
	if row.GetString("space") != space || (kind == "event" && row.GetBool("deleted")) ||
		(kind == "date" && row.GetString("kind") != "anniversary") {
		return apis.NewNotFoundError("", nil)
	}
	return nil
}

func cancel(e *core.RequestEvent) error {
	match := own(e)
	match["id"] = e.Request.PathValue("id")
	err := e.App.RunInTransaction(func(tx core.App) error {
		var row core.Record
		err := tx.RecordQuery(queue).AndWhere(match).One(&row)
		if errors.Is(err, sql.ErrNoRows) {
			return apis.NewNotFoundError("", nil)
		}
		if err != nil {
			return err
		}
		return tx.Delete(&row)
	})
	if err != nil {
		return err
	}
	return e.NoContent(http.StatusNoContent)
}
