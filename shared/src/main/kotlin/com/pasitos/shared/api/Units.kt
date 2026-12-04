package com.pasitos.shared.api

import kotlinx.serialization.Serializable

// Convenciones que comparten varios dominios de la API (12 · API, Convenciones; 13 · Base de datos).

/** Decimales del peso en kg: las medidas al nacer y las mediciones. */
const val WEIGHT_KG_DECIMALS: Int = 3

/** Decimales de la longitud, la talla y el perímetro cefálico en cm. */
const val LENGTH_CM_DECIMALS: Int = 1

/**
 * Perfil con el que se cargó un registro: la app muestra "Familia" o el nombre del profesional. Hasta
 * que los pediatras tengan acceso (I3), todo lo que se carga es GUARDIAN.
 */
@Serializable
enum class AuthorRole { GUARDIAN, PEDIATRICIAN }
