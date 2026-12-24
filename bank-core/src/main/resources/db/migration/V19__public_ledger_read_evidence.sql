CREATE INDEX IF NOT EXISTS public_journal_account_created_id ON journal_entry(account_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS public_journal_entry_account_journal ON journal_entry(account_id, journal_id, id);
