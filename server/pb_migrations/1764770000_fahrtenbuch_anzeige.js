/// <reference path="../pb_data/types.d.ts" />

// Nur für die Anzeige im Dashboard: Bei „owner“ in den fb_*-Tabellen soll die E-Mail des Kontos stehen
// statt „N/A“ (ohne „presentable“-Feld zeigt PocketBase dort nichts an). Daten und Regeln ändern sich nicht.
migrate((app) => {
  const users = app.findCollectionByNameOrId("users");
  const email = users.fields.getByName("email");
  email.presentable = true;
  app.save(users);
}, (app) => {
  const users = app.findCollectionByNameOrId("users");
  const email = users.fields.getByName("email");
  email.presentable = false;
  app.save(users);
});
