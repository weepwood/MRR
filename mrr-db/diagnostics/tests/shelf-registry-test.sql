-- Synthetic-only test; loaded into the disposable census cluster.
DO $$
BEGIN
    INSERT INTO app.mrr_shelf_registration_event
        (shelf_number,source_key,revision,state,evidence_ref,actor_id)
    VALUES (120,'allocation-ledger',1,'ALLOCATED','fixture-1',1),
           (121,'allocation-ledger',1,'VACANT','fixture-2',1),
           (126,'allocation-ledger',1,'ALLOCATED','fixture-3',1),
           (126,'vacancy-ledger',1,'VACANT','fixture-4',2);
    INSERT INTO app.mrr_shelf_registration_event
        (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
    VALUES (121,'allocation-ledger',2,'REVOKED','VACANT','fixture-5',2),
           (121,'allocation-ledger',3,'ALLOCATED','REVOKED','fixture-6',1);

    IF (SELECT count(*) FROM app.mrr_shelf_registration_event WHERE shelf_number=121) <> 3
       OR (SELECT state FROM app.v_mrr_shelf_registration_current WHERE shelf_number=121) <> 'ALLOCATED'
       OR (SELECT count(*) FROM app.v_mrr_shelf_registration_current WHERE shelf_number=126) <> 2 THEN
        RAISE EXCEPTION 'lost evidence or history';
    END IF;

    INSERT INTO app.mrr_shelf_registration_event
        (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
    VALUES (120,'allocation-ledger',2,'REVOKED','ALLOCATED','fixture-7',2);
    IF EXISTS (SELECT 1 FROM app.v_mrr_shelf_registration_current WHERE shelf_number=120) THEN
        RAISE EXCEPTION 'revoked evidence still active';
    END IF;

    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,evidence_ref,actor_id)
        VALUES (121,'allocation-ledger',1,'VACANT','duplicate',1);
        RAISE EXCEPTION 'duplicate accepted';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
        VALUES (121,'allocation-ledger',5,'REVOKED','ALLOCATED','skipped',1);
        RAISE EXCEPTION 'revision gap accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
        VALUES (121,'allocation-ledger',4,'REVOKED','VACANT','wrong-predecessor',1);
        RAISE EXCEPTION 'wrong predecessor accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
        VALUES (121,'allocation-ledger',4,'VACANT','ALLOCATED','overwrite',1);
        RAISE EXCEPTION 'direct replacement accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,evidence_ref,actor_id)
        VALUES (122,'allocation-ledger',1,'REVOKED','invalid',1);
        RAISE EXCEPTION 'initial revoke accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
        VALUES (120,'allocation-ledger',3,'REVOKED','REVOKED','repeat',1);
        RAISE EXCEPTION 'repeat revoke accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
        VALUES (122,'allocation-ledger',2,'ALLOCATED',NULL,'missing-predecessor',1);
        RAISE EXCEPTION 'null predecessor accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO app.mrr_shelf_registration_event
          (shelf_number,source_key,revision,state,evidence_ref,actor_id)
        VALUES (122,'allocation-ledger',1,'ALLOCATED',' ',1);
        RAISE EXCEPTION 'blank evidence accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        UPDATE app.mrr_shelf_registration_event SET state='VACANT' WHERE shelf_number=120;
        RAISE EXCEPTION 'update accepted';
    EXCEPTION WHEN SQLSTATE '55000' THEN NULL;
    END;
    BEGIN
        DELETE FROM app.mrr_shelf_registration_event WHERE shelf_number=120;
        RAISE EXCEPTION 'delete accepted';
    EXCEPTION WHEN SQLSTATE '55000' THEN NULL;
    END;
    BEGIN
        TRUNCATE app.mrr_shelf_registration_event;
        RAISE EXCEPTION 'truncate accepted';
    EXCEPTION WHEN SQLSTATE '55000' THEN NULL;
    END;
END $$;
