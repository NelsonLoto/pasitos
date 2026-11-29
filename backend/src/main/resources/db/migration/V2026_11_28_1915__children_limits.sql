-- I1-B4: límites del perfil de un niño que la API ya valida (12 · API, SUP-24). Los rangos de las
-- medidas al nacer no van acá porque son configurables (⚕️ PVM-06): la base solo exige que sean
-- positivas. char_length cuenta caracteres, como textLength de shared.

ALTER TABLE children
    ADD CONSTRAINT children_first_name_length
        CHECK (char_length(first_name) BETWEEN 1 AND 80 AND first_name = btrim(first_name)),
    ADD CONSTRAINT children_last_name_length
        CHECK (char_length(last_name) BETWEEN 1 AND 80 AND last_name = btrim(last_name)),
    ADD CONSTRAINT children_birth_weight_positive CHECK (birth_weight_kg > 0),
    ADD CONSTRAINT children_birth_length_positive CHECK (birth_length_cm > 0),
    ADD CONSTRAINT children_birth_head_circumference_positive CHECK (birth_head_circumference_cm > 0);
