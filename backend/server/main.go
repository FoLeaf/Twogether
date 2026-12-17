package main

import (
	"log"
	"os"

	"ganigeorgiev.com/pocketbase/pocketbase"
	"ganigeorgiev.com/pocketbase/pocketbase/plugins/jsvm"
	"ganigeorgiev.com/pocketbase/pocketbase/plugins/migratecmd"

	"twogether/server/internal/letters"
)

func main() {
	app := pocketbase.New()
	var js jsvm.Config
	flags := app.RootCmd.PersistentFlags()
	flags.StringVar(&js.HooksDir, "hooksDir", "", "JavaScript hooks directory")
	flags.StringVar(&js.MigrationsDir, "migrationsDir", "", "JavaScript migrations directory")
	flags.BoolVar(&js.HooksWatch, "hooksWatch", false, "restart on hook changes")
	flags.IntVar(&js.HooksPoolSize, "hooksPool", 2, "prewarmed JavaScript runtimes")
	automigrate := flags.Bool("automigrate", false, "generate migrations on collection changes")
	if err := app.RootCmd.ParseFlags(os.Args[1:]); err != nil {
		log.Fatal(err)
	}

	switch os.Getenv("TWOGETHER_LETTERS") {
	case "", "go":
		letters.Register(app)
	case "js":
		// The original hooks own both HTTP and cron.
	default:
		log.Fatal("TWOGETHER_LETTERS must be go or js")
	}
	jsvm.MustRegister(app, js)
	migratecmd.MustRegister(app, app.RootCmd, migratecmd.Config{
		TemplateLang: migratecmd.TemplateLangJS, Automigrate: *automigrate, Dir: js.MigrationsDir,
	})
	if err := app.Start(); err != nil {
		log.Fatal(err)
	}
}
