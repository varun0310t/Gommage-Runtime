-- The value is a CPU limit in thousandths of one core (500 = half a core). The old name read
-- like milliseconds of CPU time.
ALTER TABLE jobs RENAME COLUMN cpu_millis TO cpu_millicores;
