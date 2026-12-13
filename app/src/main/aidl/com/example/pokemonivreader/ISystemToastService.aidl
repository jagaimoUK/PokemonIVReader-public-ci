package com.example.pokemonivreader;
interface ISystemToastService {
    void destroy() = 16777114;
    String mode(int user) = 0;
    boolean setIfMatches(int user, String expected, String target) = 1;
}
