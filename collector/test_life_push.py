import unittest

import life_push

# Every amount here is made up.
NOTE = """# Money

## Budget
```json
{"not": "this one"}
```

## Dashboard numbers

Read by the phone.

```json
{
  "as_of": "2027-03-01",
  "savings": {"in_banks": 70000}
}
```

- a note after the block

### Still under the heading
```json
{"second": "block is ignored"}
```

## Later
```json
{"later": true}
```
"""


class SnapshotTests(unittest.TestCase):
    def test_the_block_under_the_heading(self):
        self.assertEqual(life_push.snapshot(NOTE), {"as_of": "2027-03-01", "savings": {"in_banks": 70000}})

    def test_another_heading(self):
        self.assertEqual(life_push.snapshot(NOTE, "Budget"), {"not": "this one"})
        self.assertEqual(life_push.snapshot(NOTE, "Later"), {"later": True})

    def test_a_plain_json_file(self):
        self.assertEqual(life_push.snapshot('{"as_of": "2027-03-01"}'), {"as_of": "2027-03-01"})

    def test_nothing_to_send(self):
        self.assertIsNone(life_push.snapshot("# Money\n\nNo numbers.\n"))
        self.assertIsNone(life_push.snapshot(NOTE, "Missing"))
        self.assertIsNone(life_push.snapshot("## Dashboard numbers\n\nsoon\n\n## Next\n```json\n{}\n```\n"))
        self.assertIsNone(life_push.snapshot("## Dashboard numbers\n```json\n{broken\n```\n"))
        self.assertIsNone(life_push.snapshot("## Dashboard numbers\n```json\n[1, 2]\n```\n"))
        self.assertIsNone(life_push.snapshot("[1, 2]"))

    def test_the_log_line_names_parts_and_never_amounts(self):
        line = life_push.describe({"as_of": "2027-03-01", "savings": {"in_banks": 70000}, "budget": {"take_home": 100000}})
        self.assertEqual(line, "2 parts (budget, savings), as of 2027-03-01")
        self.assertNotIn("70000", line)


if __name__ == "__main__":
    unittest.main()
