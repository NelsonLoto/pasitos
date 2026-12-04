-- I1-B6: reglas de las mediciones que la base puede asegurar sola (RN-CRE-03, RN-CRE-11). Los rangos
-- absolutos no van acá porque son provisorios y configurables desde I2 (⚕️ PVM-06): la base solo exige
-- que los valores sean positivos. Las reglas por edad dependen de la fecha de nacimiento del niño y
-- las valida el backend con measurementProblems de shared.

ALTER TABLE measurements
    ADD CONSTRAINT measurements_length_position_check CHECK (length_position IN ('LYING', 'STANDING')),
    ADD CONSTRAINT measurements_length_with_position CHECK ((length_cm IS NULL) = (length_position IS NULL)),
    ADD CONSTRAINT measurements_weight_positive CHECK (weight_kg > 0),
    ADD CONSTRAINT measurements_length_positive CHECK (length_cm > 0),
    ADD CONSTRAINT measurements_head_circumference_positive CHECK (head_circumference_cm > 0);
