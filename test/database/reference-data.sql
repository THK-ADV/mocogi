-- Minimal rows the fixtures refer to or copy. Only used by the embedded database.
INSERT INTO core.language (id, de_label, en_label) VALUES ('de', 'Deutsch', 'German');
INSERT INTO core.location (id, de_label, en_label) VALUES ('gm', 'Gummersbach', 'Gummersbach');
INSERT INTO core.season (id, de_label, en_label) VALUES ('ws', 'Wintersemester', 'Winter semester');
INSERT INTO core.status (id, de_label, en_label) VALUES ('active', 'Aktiv', 'Active'), ('inactive', 'Inaktiv', 'Inactive');
INSERT INTO core.module_type (id, de_label, en_label) VALUES ('module', 'Modul', 'Module'), ('generic_module', 'Generisches Modul', 'Generic module');
INSERT INTO core.assessment_method (id, de_label, en_label, source) VALUES ('written-exam', 'Klausur', 'Written exam', 'rpo'), ('oral-exam', 'Mündliche Prüfung', 'Oral exam', 'rpo'), ('project', 'Projekt', 'Project', 'rpo');
INSERT INTO core.degree (id, de_label, de_desc, en_label, en_desc) VALUES ('bsc', 'B.Sc.', '', 'B.Sc.', '');
INSERT INTO core.study_program (id, de_label, en_label, degree) VALUES ('sp', 'Studiengang', 'Study program', 'bsc');
INSERT INTO core.po (id, study_program, version, date_from) VALUES ('po1', 'sp', 1, '2020-01-01');
INSERT INTO core.identity (id, title, is_active, kind, lastname, firstname, abbreviation, campus_id, employment_type) VALUES ('abc', '', true, 'person', 'L', 'F', 'abc', 'abc', 'unknown');
INSERT INTO modules.module (id, last_modified, title, abbrev, module_type, ects, language, duration, season, workload, status, location, first_examiner, second_examiner, exam_phases, learning_outcome_de, learning_outcome_en, module_content_de, module_content_en, learning_methods_de, learning_methods_en, literature_de, literature_en, particularities_de, particularities_en)
VALUES ('00000000-0000-4000-8000-000000000001', '2020-01-01', 'M', 'M', 'module', 5, 'de', 1, 'ws', '{}', 'active', 'gm', 'abc', 'abc', '{}', '', '', '', '', '', '', '', '', '', '');
INSERT INTO exams.exam (id, name) VALUES ('00000000-0000-4000-8000-000000000002', 'E');
