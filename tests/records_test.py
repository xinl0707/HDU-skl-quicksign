"""Execute the production schema, retention query and ordering with SQLite in memory."""
import re
import sqlite3
from pathlib import Path
import unittest

source = next((Path(__file__).parents[1] / 'app/src/main').rglob('SignRecordStore.kt')).read_text()
schema = source.split('"""')[1]
retention = re.search(r'"(SELECT id FROM records ORDER BY [^"]+)"', source)[1]


class Records(unittest.TestCase):
    def test_v2_migration_keeps_old_records(self):
        db = sqlite3.connect(':memory:')
        db.execute("CREATE TABLE records(id INTEGER PRIMARY KEY, note TEXT)")
        db.execute("INSERT INTO records(note) VALUES('old')")
        db.execute(re.search(r'"(ALTER TABLE records ADD COLUMN batch_id [^"]+)"', source)[1])
        self.assertEqual(db.execute("SELECT note,batch_id FROM records").fetchall(), [('old', '')])
        db.close()

    def test_late_confirmation_updates_one_unknown(self):
        db = sqlite3.connect(':memory:')
        db.execute(schema)
        db.executemany('INSERT INTO records(status,ts_submit,ts_result) VALUES(?,1,2)', [(1,), (1,), (0,)])
        clause = re.search(r'update\("records", values, "([^"]+)"', source)[1]
        def resolve(row, status):
            db.execute('UPDATE records SET status=? WHERE ' + clause, [status, row, 1])
        resolve(1, 0)
        resolve(1, 3)
        resolve(3, 3)
        db.execute('DELETE FROM records WHERE id=2')
        resolve(2, 0)
        self.assertEqual(db.execute('SELECT id,status FROM records ORDER BY id').fetchall(), [(1,0),(3,0)])
        db.close()

    def test_keep_newest_and_tie_break_by_id(self):
        db = sqlite3.connect(':memory:')
        db.execute(schema)
        db.executemany('INSERT INTO records(status,ts_submit,ts_result) VALUES(0,?,?)',
                       [(i//2, i) for i in range(1003)])
        expired = db.execute(retention, [1000]).fetchall()
        self.assertEqual(expired, [(3,), (2,), (1,)])
        db.executemany('DELETE FROM records WHERE id=?', expired)
        self.assertEqual(db.execute('SELECT count(*),min(id),max(id) FROM records').fetchone(),
                         (1000, 4, 1003))
        self.assertEqual(db.execute(retention, [1000]).fetchall(), [])
        db.close()


if __name__ == '__main__':
    unittest.main()
