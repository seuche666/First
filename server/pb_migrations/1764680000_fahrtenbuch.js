/// <reference path="../pb_data/types.d.ts" />

// Tabellen für den Abgleich der Fahrtenbuch-App (PocketBase ab v0.23).
// Jede Zeile gehört genau einem Konto (Feld „owner“); nur dieses Konto darf sie lesen und ändern.
// Inhalt eines Eintrags steht als JSON in „data“; gelöschte Einträge bleiben als Grabstein
// („deleted“ = true), damit sie nicht vom anderen Gerät zurückkommen.

const FAHRTENBUCH_COLLECTIONS = [
  "fb_settings", "fb_milestones", "fb_expense_years", "fb_expense_rates",
  "fb_tours", "fb_days", "fb_shifts", "fb_places", "fb_stays", "fb_tracks",
];

migrate((app) => {
  const users = app.findCollectionByNameOrId("users");
  const own = "owner = @request.auth.id";

  for (const name of FAHRTENBUCH_COLLECTIONS) {
    const collection = new Collection({
      type: "base",
      name: name,
      listRule: own,
      viewRule: own,
      createRule: "@request.auth.id != '' && owner = @request.auth.id",
      updateRule: own + " && (@request.body.owner:isset = false || @request.body.owner = @request.auth.id)",
      deleteRule: own,
      fields: [
        { type: "relation", name: "owner", required: true, collectionId: users.id, maxSelect: 1, cascadeDelete: true },
        { type: "text", name: "key", required: true, max: 200 },
        { type: "bool", name: "deleted" },
        { type: "text", name: "device", max: 100 },
        { type: "json", name: "data", maxSize: 5000000 },
        { type: "autodate", name: "created", onCreate: true, onUpdate: false },
        { type: "autodate", name: "updated", onCreate: true, onUpdate: true },
      ],
      indexes: [
        "CREATE UNIQUE INDEX `idx_" + name + "_key` ON `" + name + "` (`owner`, `key`)",
        "CREATE INDEX `idx_" + name + "_updated` ON `" + name + "` (`owner`, `updated`)",
      ],
    });
    app.save(collection);
  }

  // Mehrere Änderungen in einer Anfrage hochladen (Batch-API)
  const settings = app.settings();
  settings.batch.enabled = true;
  settings.batch.maxRequests = 100;
  settings.batch.maxBodySize = 64 * 1024 * 1024;
  app.save(settings);
}, (app) => {
  // Rückgängig: Tabellen des Fahrtenbuchs entfernen, Batch-API wieder aus
  for (const name of FAHRTENBUCH_COLLECTIONS.slice().reverse()) {
    try {
      app.delete(app.findCollectionByNameOrId(name));
    } catch (e) {
      // Tabelle gibt es nicht (mehr)
    }
  }
  const settings = app.settings();
  settings.batch.enabled = false;
  app.save(settings);
});
