// Run before T3 0.1.18 starts, with the runtime's private userdata as cwd.
// A loopback relay must be owned before T3 can use a persisted bearer, even
// when the daemon's separate link file is missing. Keep the row and secret
// for normal peerLinks.unlink, but remove all destinations for an orphan.
#include <sqlite3.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char** argv) {
    if (argc != 3) return 1;
    sqlite3* db = NULL;
    sqlite3_stmt* stmt = NULL;
    int result = 1;
    if (sqlite3_open_v2("statev2.sqlite", &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_NOFOLLOW,
                        NULL) != SQLITE_OK)
        goto done;
    // A new database might not have reached the peer migration yet.
    if (sqlite3_prepare_v2(db,
                           "SELECT 1 FROM sqlite_master WHERE type='table' AND "
                           "name='peer_environment_links'",
                           -1, &stmt, NULL) != SQLITE_OK)
        goto done;
    int row = sqlite3_step(stmt);
    if (row == SQLITE_DONE) {
        result = 0;
        goto done;
    }
    if (row != SQLITE_ROW) goto done;
    sqlite3_finalize(stmt);
    stmt = NULL;
    const char* sql =
        "UPDATE peer_environment_links SET urls_json='[]' "
        "WHERE (urls_json='[]' OR EXISTS (SELECT 1 FROM json_each(urls_json) "
        "WHERE value LIKE 'http://127.0.0.1:%')) "
        "AND NOT (environment_id=?1 AND json_array_length(urls_json)=1 "
        "AND rtrim(json_extract(urls_json,'$[0]'),'/')=?2) RETURNING environment_id";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, NULL) != SQLITE_OK ||
        sqlite3_bind_text(stmt, 1, argv[1], -1, SQLITE_STATIC) != SQLITE_OK ||
        sqlite3_bind_text(stmt, 2, argv[2], -1, SQLITE_STATIC) != SQLITE_OK)
        goto done;
    while ((row = sqlite3_step(stmt)) == SQLITE_ROW) {
        const unsigned char* id = sqlite3_column_text(stmt, 0);
        if (!id || sqlite3_column_bytes(stmt, 0) > 256 || puts((const char*)id) < 0) goto done;
    }
    if (row == SQLITE_DONE) result = 0;
done:
    if (sqlite3_finalize(stmt) != SQLITE_OK) result = 1;
    if (sqlite3_close(db) != SQLITE_OK) result = 1;
    return result;
}
