package com.roundshot.core;

/** Injectable dice. D6 returns 1..6; D10 returns 0..9 (the "0" face counts as 0). */
public interface DiceSource {
    int rollD6();
    int rollD10();
}
